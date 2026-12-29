package com.ordershield.saga.service;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.MoneyPaise;
import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.OrderStatus;
import com.ordershield.saga.domain.OrderItemRecord;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.RiskTier;
import com.ordershield.saga.domain.SagaStatus;
import com.ordershield.saga.domain.TicketStatus;
import com.ordershield.saga.exception.InvalidStateTransitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Core human-in-the-loop approval state machine and refund/compensation executor.
 * Guarantee: APPROVAL_REQUIRED operations NEVER mutate orders or refund_ledger until
 * an OPS_LEAD approves the PENDING_APPROVAL ticket via decideApproval().
 */
@Service
public class ApprovalGateService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalGateService.class);

    private final JdbcTemplate jdbcTemplate;
    private final OrderQueryService orderQueryService;
    private final RiskPolicyEvaluator riskPolicyEvaluator;
    private final IdempotencyService idempotencyService;
    private final JsonMapper jsonMapper;

    public ApprovalGateService(
            JdbcTemplate jdbcTemplate,
            OrderQueryService orderQueryService,
            RiskPolicyEvaluator riskPolicyEvaluator,
            IdempotencyService idempotencyService,
            JsonMapper jsonMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.orderQueryService = orderQueryService;
        this.riskPolicyEvaluator = riskPolicyEvaluator;
        this.idempotencyService = idempotencyService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Evaluates risk tier for a requested action.
     * - AUTO_SAFE: executes immediately and writes AUTO_EXECUTED ticket + refund_ledger entry + outbox event.
     * - APPROVAL_REQUIRED: creates PENDING_APPROVAL ticket only (zero ledger/order balance mutation).
     */
    @Transactional
    public ResolutionTicket submitAction(
            String orderId,
            String sessionId,
            String requestedBy,
            ActionType requestedAction,
            long amountPaise,
            boolean returnRequired,
            List<String> policyCitations,
            String rationale,
            String suppliedIdempotencyKey) {

        OrderRecord order = orderQueryService.lockOrder(orderId);
        MoneyPaise amount = MoneyPaise.ofPaise(amountPaise);
        if (amount.isZero() && requestedAction == ActionType.SAGA_COMPENSATION) {
            amount = order.refundableBalance();
        }
        if (amount.isZero()) {
            throw new InvalidStateTransitionException("Action amount must be greater than zero paise.");
        }

        RiskPolicyEvaluator.RiskDecision decision = riskPolicyEvaluator.evaluate(requestedAction, amount, returnRequired);
        String canonical = orderId + "|" + decision.resolvedAction() + "|" + amount.value() + "|" + returnRequired;
        String attempt = suppliedIdempotencyKey == null || suppliedIdempotencyKey.isBlank()
                ? canonical
                : suppliedIdempotencyKey.trim();
        String idemKey = "order:" + orderId + ":attempt:" + IdempotencyService.sha256(attempt);
        Optional<String> previous = idempotencyService.claimOrGetPrevious(idemKey, "SUBMIT_" + decision.resolvedAction(), canonical);
        if (previous.isPresent()) {
            return jsonMapper.readValue(previous.get(), ResolutionTicket.class);
        }

        try {
            if (amount.isGreaterThan(order.refundableBalance())) {
                throw new InvalidStateTransitionException(
                        "Requested amount " + amount.formatInr()
                                + " exceeds refundable balance " + order.refundableBalance().formatInr()
                                + " on order " + orderId);
            }
            validateRefundEligibility(order, amount, requestedAction);
            RiskPolicyEvaluator.RiskDecision effective =
                    riskPolicyEvaluator.applyCumulativeLimit(decision, order.refundedPaise(), amount);

            String ticketId = "TKT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            String citationsJson = jsonMapper.writeValueAsString(policyCitations == null ? List.of() : policyCitations);
            String fullRationale = rationale + " [Policy Gate: " + effective.reason() + "]";

            TicketStatus initialStatus = effective.requiresApproval()
                    ? TicketStatus.PENDING_APPROVAL
                    : TicketStatus.AUTO_EXECUTED;

            Instant now = Instant.now();
            jdbcTemplate.update(
                    """
                    INSERT INTO resolution_tickets (
                        ticket_id, order_id, session_id, requested_by, action_type, risk_tier,
                        status, amount_paise, return_required, policy_citations_json, rationale,
                        idempotency_key, executed_at, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    ticketId, orderId, sessionId, requestedBy,
                    effective.resolvedAction().name(), effective.riskTier().name(),
                    initialStatus.name(), amount.value(), returnRequired, citationsJson,
                    fullRationale, idemKey,
                    effective.requiresApproval() ? null : java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now)
            );

            if (effective.requiresApproval()) {
                // Record outbox event announcing human approval ticket creation — NEVER mutating refund_ledger!
                jdbcTemplate.update(
                        "UPDATE orders SET order_status = ?, updated_at = NOW(), version = version + 1 WHERE order_id = ?",
                        order.orderStatus() == OrderStatus.STUCK_SAGA
                                ? OrderStatus.STUCK_SAGA.name()
                                : OrderStatus.REFUND_PENDING_APPROVAL.name(),
                        orderId
                );
                insertOutboxEvent(
                        orderId,
                        "APPROVAL_TICKET_CREATED",
                        "HUMAN_APPROVAL_GATE",
                        "PENDING_APPROVAL",
                        amount.value(),
                        "{\"ticketId\":\"" + ticketId + "\",\"action\":\"" + effective.resolvedAction() + "\"}"
                );
                log.info("Created PENDING_APPROVAL ticket={} order={} amount={} action={}",
                        ticketId, orderId, amount.formatInr(), effective.resolvedAction());
            } else {
                // AUTO_SAFE: mutate ledger & order atomically inside the same transaction
                executeLedgerAndOrderMutation(
                        order, ticketId, effective.resolvedAction(), amount, idemKey + ":ledger", requestedBy,
                        "AUTO_SAFE execution: " + effective.reason()
                );
                log.info("Auto-executed AUTO_SAFE ticket={} order={} amount={}",
                        ticketId, orderId, amount.formatInr());
            }

            ResolutionTicket saved = orderQueryService.getTicket(ticketId);
            idempotencyService.markCompleted(idemKey, jsonMapper.writeValueAsString(saved));
            return saved;
        } catch (RuntimeException ex) {
            idempotencyService.markFailed(idemKey);
            throw ex;
        }
    }

    /**
     * OPS_LEAD approval decision handler. Transitions PENDING_APPROVAL -> APPROVED (executes mutation)
     * or REJECTED (restores/leaves ledger completely untouched).
     */
    @Transactional
    public ResolutionTicket decideApproval(String ticketId, boolean approve, String reviewerEmail, String reviewerNotes) {
        ResolutionTicket ticket = orderQueryService.getTicket(ticketId);
        OrderRecord order = orderQueryService.lockOrder(ticket.orderId());
        ticket = orderQueryService.getTicket(ticketId);
        if (ticket.status() != TicketStatus.PENDING_APPROVAL) {
            throw new InvalidStateTransitionException(
                    "Ticket " + ticketId + " is already in terminal state " + ticket.status());
        }
        Instant now = Instant.now();

        if (!approve) {
            int updated = jdbcTemplate.update(
                    """
                    UPDATE resolution_tickets
                    SET status = 'REJECTED', reviewer_email = ?, reviewer_notes = ?, decided_at = ?
                    WHERE ticket_id = ? AND status = 'PENDING_APPROVAL'
                    """,
                    reviewerEmail, reviewerNotes, java.sql.Timestamp.from(now), ticketId
            );
            if (updated != 1) {
                throw new InvalidStateTransitionException("Concurrent modification detected for ticket " + ticketId);
            }
            OrderStatus reverted = order.orderStatus() == OrderStatus.REFUND_PENDING_APPROVAL
                    ? OrderStatus.DISPUTED
                    : order.orderStatus();
            jdbcTemplate.update(
                    "UPDATE orders SET order_status = ?, updated_at = NOW(), version = version + 1 WHERE order_id = ?",
                    reverted.name(), order.orderId()
            );
            insertOutboxEvent(
                    order.orderId(),
                    "APPROVAL_REJECTED",
                    "HUMAN_APPROVAL_GATE",
                    "REJECTED",
                    0L,
                    "{\"ticketId\":\"" + ticketId + "\",\"reviewer\":\"" + reviewerEmail + "\"}"
            );
            return orderQueryService.getTicket(ticketId);
        }

        MoneyPaise amount = MoneyPaise.ofPaise(ticket.amountPaise());
        if (amount.isGreaterThan(order.refundableBalance())) {
            throw new InvalidStateTransitionException(
                    "Cannot approve ticket " + ticketId + ": amount " + amount.formatInr()
                            + " exceeds remaining refundable balance " + order.refundableBalance().formatInr());
        }

        int updated = jdbcTemplate.update(
                """
                UPDATE resolution_tickets
                SET status = 'APPROVED', reviewer_email = ?, reviewer_notes = ?, decided_at = ?, executed_at = ?
                WHERE ticket_id = ? AND status = 'PENDING_APPROVAL'
                """,
                reviewerEmail, reviewerNotes, java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), ticketId
        );
        if (updated != 1) {
            throw new InvalidStateTransitionException("Concurrent modification detected for ticket " + ticketId);
        }

        executeLedgerAndOrderMutation(
                order,
                ticketId,
                ticket.actionType(),
                amount,
                "approve:" + ticketId,
                reviewerEmail,
                "Approved by " + reviewerEmail + ": " + (reviewerNotes == null ? "" : reviewerNotes)
        );
        return orderQueryService.getTicket(ticketId);
    }

    private void executeLedgerAndOrderMutation(
            OrderRecord order,
            String ticketId,
            ActionType actionType,
            MoneyPaise amount,
            String ledgerIdempotencyKey,
            String actor,
            String notes) {

        String entryType = actionType == ActionType.SAGA_COMPENSATION
                ? "SAGA_COMPENSATION_REVERSAL"
                : "REFUND_ISSUED";
        String ledgerId = "LDG-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        jdbcTemplate.update(
                """
                INSERT INTO refund_ledger (
                    ledger_id, order_id, ticket_id, entry_type, amount_paise, currency,
                    idempotency_key, executed_by, notes
                ) VALUES (?, ?, ?, ?, ?, 'INR', ?, ?, ?)
                """,
                ledgerId, order.orderId(), ticketId, entryType, amount.value(),
                ledgerIdempotencyKey, actor, notes
        );

        long newRefunded = Math.addExact(order.refundedPaise(), amount.value());
        boolean fullyRefunded = newRefunded >= order.totalPaise();

        OrderStatus nextOrderStatus;
        SagaStatus nextSagaStatus;
        if (actionType == ActionType.SAGA_COMPENSATION) {
            nextOrderStatus = OrderStatus.CANCELLED_COMPENSATED;
            nextSagaStatus = SagaStatus.COMPENSATED;
        } else {
            nextOrderStatus = fullyRefunded ? OrderStatus.REFUNDED : OrderStatus.PARTIALLY_REFUNDED;
            nextSagaStatus = order.sagaStatus();
        }

        int updated = jdbcTemplate.update(
                """
                UPDATE orders
                SET refunded_paise = refunded_paise + ?, order_status = ?, saga_status = ?, updated_at = NOW(), version = version + 1
                WHERE order_id = ? AND refunded_paise = ? AND refunded_paise <= total_paise - ?
                """,
                amount.value(), nextOrderStatus.name(), nextSagaStatus.name(),
                order.orderId(), order.refundedPaise(), amount.value()
        );
        if (updated != 1) {
            throw new InvalidStateTransitionException(
                    "Concurrent refund or cumulative refund limit reached for order " + order.orderId());
        }

        insertOutboxEvent(
                order.orderId(),
                actionType == ActionType.SAGA_COMPENSATION ? "SAGA_COMPENSATION_EXECUTED" : "REFUND_EXECUTED",
                actionType == ActionType.SAGA_COMPENSATION ? "PAYMENT_REVERSAL" : "REFUND_SETTLEMENT",
                "SUCCEEDED",
                amount.value(),
                "{\"ledgerId\":\"" + ledgerId + "\",\"ticketId\":\"" + ticketId + "\",\"amountPaise\":" + amount.value() + "}"
        );
    }

    private void validateRefundEligibility(OrderRecord order, MoneyPaise amount, ActionType requestedAction) {
        if (requestedAction == ActionType.SAGA_COMPENSATION) {
            return;
        }
        if (order.deliveredAt() == null) {
            throw new InvalidStateTransitionException("Refund is not eligible before order delivery.");
        }
        Instant expiresAt = order.deliveredAt().plusSeconds(order.returnWindowDays() * 86_400L);
        if (Instant.now().isAfter(expiresAt)) {
            throw new InvalidStateTransitionException(
                    "Refund is not eligible: the " + order.returnWindowDays() + "-day return window has expired.");
        }

        long eligiblePaise = order.items().stream()
                .filter(OrderItemRecord::returnEligible)
                .mapToLong(OrderItemRecord::lineTotalPaise)
                .reduce(0L, Math::addExact);
        long eligibleRemaining = Math.max(
                0L,
                Math.min(order.totalPaise(), eligiblePaise) - order.refundedPaise()
        );
        if (eligibleRemaining == 0L) {
            throw new InvalidStateTransitionException("Refund is not eligible: no refundable items remain.");
        }
        if (amount.value() > eligibleRemaining) {
            throw new InvalidStateTransitionException(
                    "Requested amount exceeds the remaining value of return-eligible items.");
        }
    }

    public String insertOutboxEvent(
            String orderId,
            String eventType,
            String sagaStep,
            String status,
            long amountPaise,
            String payloadJson) {
        String eventId = "EVT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        jdbcTemplate.update(
                """
                INSERT INTO saga_events (
                    event_id, order_id, event_type, saga_step, status, amount_paise,
                    payload_json, outbox_state, attempts, next_attempt_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, NOW())
                """,
                eventId, orderId, eventType, sagaStep, status, amountPaise, payloadJson
        );
        return eventId;
    }
}
