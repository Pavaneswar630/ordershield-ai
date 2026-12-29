package com.ordershield.agent.tools;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.OrderTimeline;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.ReturnWindowCheck;
import com.ordershield.saga.domain.SagaEventRecord;
import com.ordershield.saga.service.ApprovalGateService;
import com.ordershield.saga.service.OrderQueryService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Risk-tiered @Tool suite registered with the OrderShield AI ChatClient.
 *
 * AUTO_SAFE tools execute immediately:
 *   - getOrderTimeline, inspectSagaEvents, verifyReturnWindow
 *   - initiateStandardRefund (ONLY if amount <= ₹5,000 / 500,000 paise; otherwise escalated)
 *
 * APPROVAL_REQUIRED tools ALWAYS create a PENDING_APPROVAL ticket and never mutate refund_ledger:
 *   - requestNoReturnRefund
 *   - requestStuckSagaCompensation
 */
@Component
public class OrderResolutionTools {

    private final OrderQueryService orderQueryService;
    private final ApprovalGateService approvalGateService;

    public OrderResolutionTools(OrderQueryService orderQueryService, ApprovalGateService approvalGateService) {
        this.orderQueryService = orderQueryService;
        this.approvalGateService = approvalGateService;
    }

    @Tool(description = "AUTO_SAFE (read-only): Fetch full order timeline including items, saga events, approval tickets, refund ledger, and return window status.")
    public OrderTimeline getOrderTimeline(
            @ToolParam(description = "The unique order ID, e.g. ORD-AMZ-1001 or ORD-SAGA-9001") String orderId) {
        AgentToolContext.requireOrder(orderId);
        AgentToolContext.recordToolCall("getOrderTimeline");
        return orderQueryService.getOrderTimeline(orderId);
    }

    @Tool(description = "AUTO_SAFE (read-only): Inspect saga outbox events and failure reasons for a marketplace order.")
    public List<SagaEventRecord> inspectSagaEvents(
            @ToolParam(description = "The unique order ID") String orderId) {
        AgentToolContext.requireOrder(orderId);
        AgentToolContext.recordToolCall("inspectSagaEvents");
        return orderQueryService.inspectSagaEvents(orderId);
    }

    @Tool(description = "AUTO_SAFE (read-only): Verify whether an order is currently within its return eligibility window.")
    public ReturnWindowCheck verifyReturnWindow(
            @ToolParam(description = "The unique order ID") String orderId) {
        AgentToolContext.requireOrder(orderId);
        AgentToolContext.recordToolCall("verifyReturnWindow");
        return orderQueryService.verifyReturnWindow(orderId);
    }

    @Tool(description = "Risk-tiered refund execution: Standard return-backed refund. AUTO_SAFE when <= 500000 paise (₹5,000.00); deterministically escalated to PENDING_APPROVAL when > 500000 paise.")
    public ResolutionTicket initiateStandardRefund(
            @ToolParam(description = "The unique order ID") String orderId,
            @ToolParam(description = "Exact refund amount in INTEGER PAISE (1 INR = 100 paise). Example: ₹1,299.00 = 129900") long amountPaise,
            @ToolParam(description = "Clear policy-grounded justification for this refund") String rationale,
            @ToolParam(description = "List of cited policy IDs, e.g. [\"POL-AMZ-RET-02\"]") List<String> policyCitations) {

        AgentToolContext.requireOrder(orderId);
        AgentToolContext.Scope scope = AgentToolContext.current();
        AgentToolContext.recordToolCall("initiateStandardRefund");
        ResolutionTicket ticket = approvalGateService.submitAction(
                orderId,
                scope.sessionId(),
                scope.requestedBy(),
                ActionType.STANDARD_REFUND,
                amountPaise,
                !scope.noReturnRequested(),
                policyCitations,
                rationale,
                scope.idempotencyKey()
        );
        AgentToolContext.recordTicketId(ticket.ticketId());
        return ticket;
    }

    @Tool(description = "APPROVAL_REQUIRED: Request a full or partial refund WITHOUT requiring physical item return. Always creates a PENDING_APPROVAL ticket for OPS_LEAD review and never mutates the refund ledger directly.")
    public ResolutionTicket requestNoReturnRefund(
            @ToolParam(description = "The unique order ID") String orderId,
            @ToolParam(description = "Exact refund amount in INTEGER PAISE (1 INR = 100 paise)") long amountPaise,
            @ToolParam(description = "Detailed reason why no-return refund is requested") String rationale,
            @ToolParam(description = "List of cited policy IDs") List<String> policyCitations) {

        AgentToolContext.requireOrder(orderId);
        AgentToolContext.Scope scope = AgentToolContext.current();
        AgentToolContext.recordToolCall("requestNoReturnRefund");
        ResolutionTicket ticket = approvalGateService.submitAction(
                orderId,
                scope.sessionId(),
                scope.requestedBy(),
                ActionType.NO_RETURN_REFUND,
                amountPaise,
                false,
                policyCitations,
                rationale,
                scope.idempotencyKey()
        );
        AgentToolContext.recordTicketId(ticket.ticketId());
        return ticket;
    }

    @Tool(description = "APPROVAL_REQUIRED: Request saga compensation (payment reversal) for an order stuck in PAYMENT_CAPTURED with INVENTORY_RESERVE_FAILED. Always writes a PENDING_APPROVAL ticket for OPS_LEAD review.")
    public ResolutionTicket requestStuckSagaCompensation(
            @ToolParam(description = "The unique stuck order ID, e.g. ORD-SAGA-9001") String orderId,
            @ToolParam(description = "Diagnostic summary explaining why compensation is required") String rationale,
            @ToolParam(description = "List of cited policy IDs, e.g. [\"POL-FLK-SAGA-03\"]") List<String> policyCitations) {

        AgentToolContext.requireOrder(orderId);
        AgentToolContext.Scope scope = AgentToolContext.current();
        AgentToolContext.recordToolCall("requestStuckSagaCompensation");
        ResolutionTicket ticket = approvalGateService.submitAction(
                orderId,
                scope.sessionId(),
                scope.requestedBy(),
                ActionType.SAGA_COMPENSATION,
                0L,
                false,
                policyCitations,
                rationale,
                scope.idempotencyKey()
        );
        AgentToolContext.recordTicketId(ticket.ticketId());
        return ticket;
    }
}
