package com.ordershield.agent.service;

import com.ordershield.agent.advisor.PiiMasker;
import com.ordershield.agent.advisor.PolicyRagAdvisor;
import com.ordershield.agent.model.DisputeRequest;
import com.ordershield.agent.model.ResolutionPlan;
import com.ordershield.agent.policy.PolicySeedData;
import com.ordershield.agent.tools.AgentToolContext;
import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.MoneyPaise;
import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.OrderStatus;
import com.ordershield.saga.domain.PolicyRecord;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.ReturnWindowCheck;
import com.ordershield.saga.domain.RiskTier;
import com.ordershield.saga.domain.SagaStatus;
import com.ordershield.saga.service.ApprovalGateService;
import com.ordershield.saga.service.IdempotencyService;
import com.ordershield.saga.service.OrderQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Orchestrates dispute resolution via Gemini ChatClient + Session API + PgVectorStore RAG.
 * Falls back cleanly to a deterministic, policy-grounded resolver when GEMINI_API_KEY is unset
 * so free-tier reviewers can still exercise the approval gate and saga recovery end-to-end.
 */
@Service
public class OrderResolutionAgent {

    private static final Logger log = LoggerFactory.getLogger(OrderResolutionAgent.class);

    private final OrderQueryService orderQueryService;
    private final ApprovalGateService approvalGateService;
    private final ChatClient chatClient;

    public OrderResolutionAgent(
            OrderQueryService orderQueryService,
            ApprovalGateService approvalGateService,
            ObjectProvider<ChatClient> chatClientProvider) {
        this.orderQueryService = orderQueryService;
        this.approvalGateService = approvalGateService;
        this.chatClient = chatClientProvider.getIfAvailable();
    }

    public ResolutionPlan resolve(DisputeRequest request, String actorEmail) {
        OrderRecord order = orderQueryService.getOrder(request.orderId());
        String sessionId = (request.sessionId() == null || request.sessionId().isBlank())
                ? "sess-" + order.orderId() + "-" + UUID.randomUUID().toString().substring(0, 8)
                : request.sessionId().trim();

        String category = resolveCategory(order, request.categoryOverride());
        PiiMasker.RedactionResult piiCheck = PiiMasker.mask(request.message());
        String idempotencyKey = request.idempotencyKey() == null || request.idempotencyKey().isBlank()
                ? "dispute:" + order.orderId() + ":" + IdempotencyService.sha256(
                        order.orderId() + "|" + request.message() + "|" + category + "|"
                                + request.requestedRefundPaise() + "|" + request.noReturnRequested())
                : request.idempotencyKey().trim();

        if (chatClient != null) {
            try {
                return resolveWithGemini(
                        request, order, sessionId, category, actorEmail, piiCheck.redactionCount(), idempotencyKey);
            } catch (Exception ex) {
                log.warn("Gemini ChatClient failed for order={} (falling back to deterministic policy planner): {}",
                        order.orderId(), ex.getMessage());
            }
        }

        return resolveDeterministic(request, order, sessionId, category, actorEmail, piiCheck, idempotencyKey);
    }

    private ResolutionPlan resolveWithGemini(
            DisputeRequest request,
            OrderRecord order,
            String sessionId,
            String category,
            String actorEmail,
            int piiCount,
            String idempotencyKey) {

        AgentToolContext.set(sessionId, actorEmail, idempotencyKey,
                order.orderId(), request.noReturnRequested());
        try {
            String userPrompt = """
                    Order ID: %s
                    Marketplace: %s
                    Category: %s
                    Requested Refund (paise, optional): %s
                    No-Return Refund Requested: %s
                    Customer Message: %s
                    """.formatted(
                    order.orderId(),
                    order.marketplace(),
                    category,
                    request.requestedRefundPaise() == null ? "derive from order items/policy" : request.requestedRefundPaise(),
                    request.noReturnRequested(),
                    request.message()
            );

            ResolutionPlan plan = chatClient.prompt()
                    .user(userPrompt)
                    .advisors(spec -> {
                        spec.param("sessionId", sessionId);
                        spec.param(PolicyRagAdvisor.CTX_MARKETPLACE, order.marketplace().name());
                        spec.param(PolicyRagAdvisor.CTX_CATEGORY, category);
                        spec.param(PolicyRagAdvisor.CTX_AS_OF_EPOCH_DAY, LocalDate.now().toEpochDay());
                    })
                    .call()
                    .entity(ResolutionPlan.class);

            String ticketId = plan.approvalTicketId();
            List<String> created = AgentToolContext.current().createdTicketIds();
            if ((ticketId == null || ticketId.isBlank()) && !created.isEmpty()) {
                ticketId = created.getLast();
            }

            MoneyPaise refund = MoneyPaise.ofPaise(Math.max(0L, plan.refundAmountPaise()));
            return new ResolutionPlan(
                    order.orderId(),
                    plan.disputeType(),
                    plan.recommendedAction(),
                    refund.value(),
                    refund.formatInr(),
                    plan.riskTier(),
                    plan.requiresApproval(),
                    ticketId,
                    plan.policyCitations(),
                    plan.rationale(),
                    plan.customerMessage(),
                    plan.nextSteps(),
                    piiCount,
                    "GEMINI_2_5_FLASH",
                    List.copyOf(AgentToolContext.current().toolCalls())
            );
        } finally {
            AgentToolContext.clear();
        }
    }

    /**
     * Deterministic policy-grounded resolver used when GEMINI_API_KEY is not configured.
     * Exercises the exact same ApprovalGateService risk tiers and PostgreSQL persistence.
     */
    private ResolutionPlan resolveDeterministic(
            DisputeRequest request,
            OrderRecord order,
            String sessionId,
            String category,
            String actorEmail,
            PiiMasker.RedactionResult piiCheck,
            String idempotencyKey) {

        String lowerMsg = piiCheck.maskedText().toLowerCase(Locale.ROOT);
        ReturnWindowCheck window = orderQueryService.verifyReturnWindow(order.orderId());
        List<String> citations = matchingPolicyIds(order.marketplace().name(), category);

        boolean isStuckSaga = order.sagaStatus() == SagaStatus.INVENTORY_RESERVE_FAILED
                || order.orderStatus() == OrderStatus.STUCK_SAGA
                || lowerMsg.contains("stuck") || lowerMsg.contains("saga") || lowerMsg.contains("inventory");

        if (isStuckSaga) {
            ResolutionTicket ticket = approvalGateService.submitAction(
                    order.orderId(), sessionId, actorEmail,
                    ActionType.SAGA_COMPENSATION,
                    order.refundableBalance().value(),
                    false,
                    citations.isEmpty() ? List.of("POL-FLK-SAGA-03") : citations,
                    "Order stuck in PAYMENT_CAPTURED with INVENTORY_RESERVE_FAILED; requires OPS_LEAD payment reversal sign-off.",
                    idempotencyKey
            );
            return new ResolutionPlan(
                    order.orderId(),
                    "STUCK_SAGA_RECOVERY",
                    "ESCALATED_SAGA_COMPENSATION",
                    ticket.amountPaise(),
                    ticket.amountFormatted(),
                    RiskTier.APPROVAL_REQUIRED,
                    true,
                    ticket.ticketId(),
                    ticket.policyCitations(),
                    ticket.rationale(),
                    "We identified a stuck inventory reservation after your payment was captured. An Ops Lead approval ticket (" + ticket.ticketId() + ") has been opened to safely reverse " + ticket.amountFormatted() + ".",
                    List.of("Verify gateway capture reference " + order.paymentRef(), "OPS_LEAD approves " + ticket.ticketId() + " in Ops Approval Queue", "Outbox emits SAGA_COMPENSATION_EXECUTED"),
                    piiCheck.redactionCount(),
                    "POLICY_FALLBACK_NO_GEMINI_KEY",
                    List.of("requestStuckSagaCompensation")
            );
        }

        boolean noReturn = request.noReturnRequested()
                || lowerMsg.contains("without return")
                || lowerMsg.contains("no return")
                || lowerMsg.contains("no-return")
                || lowerMsg.contains("keep the item");

        long amountPaise = request.requestedRefundPaise() != null && request.requestedRefundPaise() > 0
                ? request.requestedRefundPaise()
                : (lowerMsg.contains("sla") || lowerMsg.contains("delay") || lowerMsg.contains("late"))
                ? MoneyPaise.ofRupees(250).value()
                : order.refundableBalance().value();

        if (amountPaise <= 0L) {
            return new ResolutionPlan(
                    order.orderId(),
                    "ALREADY_REFUNDED",
                    "NO_ACTION_REQUIRED",
                    0L,
                    MoneyPaise.ZERO.formatInr(),
                    RiskTier.AUTO_SAFE,
                    false,
                    null,
                    citations,
                    "Order has zero refundable balance remaining.",
                    "This order has already been fully refunded (" + order.refundedFormatted() + ").",
                    List.of("Share refund ledger receipt with customer"),
                    piiCheck.redactionCount(),
                    "POLICY_FALLBACK_NO_GEMINI_KEY",
                    List.of()
            );
        }

        ActionType actionType = noReturn ? ActionType.NO_RETURN_REFUND : ActionType.STANDARD_REFUND;
        String rationale = noReturn
                ? "Customer requested refund without physical return; routed through mandatory OPS_LEAD gate."
                : "Return-backed dispute evaluated against active policy window (" + window.explanation() + ").";

        ResolutionTicket ticket = approvalGateService.submitAction(
                order.orderId(),
                sessionId,
                actorEmail,
                actionType,
                amountPaise,
                !noReturn,
                citations,
                rationale,
                idempotencyKey
        );

        boolean needsApproval = ticket.riskTier() == RiskTier.APPROVAL_REQUIRED;
        String msg = needsApproval
                ? "Your request for " + ticket.amountFormatted() + " requires Ops Lead review. Ticket " + ticket.ticketId() + " has been created and no funds have been mutated yet."
                : "Your refund of " + ticket.amountFormatted() + " has been approved automatically under AUTO_SAFE policy (" + ticket.ticketId() + ").";

        List<String> steps = needsApproval
                ? List.of("Ticket " + ticket.ticketId() + " queued in Ops Approval Queue", "OPS_LEAD reviews citations " + citations, "Ledger updates only upon approval")
                : List.of("Refund ledger entry recorded atomically", "Pickup/credit confirmation sent to customer");

        return new ResolutionPlan(
                order.orderId(),
                noReturn ? "NO_RETURN_DISPUTE" : (amountPaise > MoneyPaise.AUTO_REFUND_THRESHOLD.value() ? "HIGH_VALUE_RETURN" : "STANDARD_RETURN"),
                needsApproval ? "PENDING_OPS_APPROVAL" : "AUTO_REFUND_EXECUTED",
                ticket.amountPaise(),
                ticket.amountFormatted(),
                ticket.riskTier(),
                needsApproval,
                ticket.ticketId(),
                ticket.policyCitations(),
                ticket.rationale(),
                msg,
                steps,
                piiCheck.redactionCount(),
                "POLICY_FALLBACK_NO_GEMINI_KEY",
                List.of(noReturn ? "requestNoReturnRefund" : "initiateStandardRefund")
        );
    }

    private String resolveCategory(OrderRecord order, String override) {
        if (override != null && !override.isBlank()) {
            return override.trim().toUpperCase(Locale.ROOT);
        }
        return order.items().isEmpty() ? "GENERAL" : order.items().getFirst().category().toUpperCase(Locale.ROOT);
    }

    private List<String> matchingPolicyIds(String marketplace, String category) {
        return PolicySeedData.defaultPolicies().stream()
                .filter(p -> p.marketplace().name().equalsIgnoreCase(marketplace))
                .filter(p -> p.category().equalsIgnoreCase(category) || p.category().equalsIgnoreCase("GENERAL"))
                .map(PolicyRecord::policyId)
                .toList();
    }
}
