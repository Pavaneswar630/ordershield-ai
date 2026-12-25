package com.ordershield.mcp.tools;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.OrderTimeline;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.ReturnWindowCheck;
import com.ordershield.saga.domain.SagaEventRecord;
import com.ordershield.saga.service.ApprovalGateService;
import com.ordershield.saga.service.OrderQueryService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Spring AI 2.1 MCP Server tools exposed under protocol=MODERN at /mcp.
 *
 * Read-only diagnostics (AUTO_SAFE):
 *   - getOrderTimeline
 *   - inspectSagaEvents
 *   - verifyReturnWindow
 *
 * Gated approval-backed actions (ALWAYS PENDING_APPROVAL — never mutate refund_ledger):
 *   - issueFullRefundWithoutReturn
 *   - triggerSagaCompensation
 */
@Service
public class OrderShieldMcpTools {

    private final OrderQueryService orderQueryService;
    private final ApprovalGateService approvalGateService;

    public OrderShieldMcpTools(OrderQueryService orderQueryService, ApprovalGateService approvalGateService) {
        this.orderQueryService = orderQueryService;
        this.approvalGateService = approvalGateService;
    }

    @McpTool(description = "Read-only diagnostic: Retrieve full timeline, items, saga events, approval tickets, refund ledger, and return window for an order.")
    public OrderTimeline getOrderTimeline(
            @McpToolParam(description = "Order identifier, e.g. ORD-AMZ-1001 or ORD-SAGA-9001", required = true) String orderId) {
        return orderQueryService.getOrderTimeline(orderId);
    }

    @McpTool(description = "Read-only diagnostic: Inspect saga outbox events and failure details for a marketplace order.")
    public List<SagaEventRecord> inspectSagaEvents(
            @McpToolParam(description = "Order identifier", required = true) String orderId) {
        return orderQueryService.inspectSagaEvents(orderId);
    }

    @McpTool(description = "Read-only diagnostic: Check whether an order is within its marketplace return eligibility window.")
    public ReturnWindowCheck verifyReturnWindow(
            @McpToolParam(description = "Order identifier", required = true) String orderId) {
        return orderQueryService.verifyReturnWindow(orderId);
    }

    @McpTool(description = "Gated APPROVAL_REQUIRED action: Queue a PENDING_APPROVAL ticket for a full refund without physical item return. Never mutates refund_ledger until OPS_LEAD approves.")
    public ResolutionTicket issueFullRefundWithoutReturn(
            @McpToolParam(description = "Order identifier", required = true) String orderId,
            @McpToolParam(description = "Refund amount in integer paise (1 INR = 100 paise)", required = true) long amountPaise,
            @McpToolParam(description = "Evidence and policy justification", required = true) String rationale,
            @McpToolParam(description = "Idempotency key to prevent duplicate tickets", required = false) String idempotencyKey) {

        return approvalGateService.submitAction(
                orderId,
                "mcp-modern",
                currentPrincipal(),
                ActionType.NO_RETURN_REFUND,
                amountPaise,
                false,
                List.of("POL-AMZ-TIER-04"),
                "[MCP] " + rationale,
                idempotencyKey
        );
    }

    @McpTool(description = "Gated APPROVAL_REQUIRED action: Queue a PENDING_APPROVAL saga compensation ticket for a stuck order (PAYMENT_CAPTURED + INVENTORY_RESERVE_FAILED). Never mutates refund_ledger until OPS_LEAD approves.")
    public ResolutionTicket triggerSagaCompensation(
            @McpToolParam(description = "Stuck order identifier, e.g. ORD-SAGA-9001", required = true) String orderId,
            @McpToolParam(description = "Root-cause diagnosis for OPS_LEAD review", required = true) String rationale,
            @McpToolParam(description = "Idempotency key to prevent duplicate compensation tickets", required = false) String idempotencyKey) {

        return approvalGateService.submitAction(
                orderId,
                "mcp-modern",
                currentPrincipal(),
                ActionType.SAGA_COMPENSATION,
                0L,
                false,
                List.of("POL-FLK-SAGA-03"),
                "[MCP] " + rationale,
                idempotencyKey
        );
    }

    private String currentPrincipal() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "mcp-client@ordershield.ai";
    }
}
