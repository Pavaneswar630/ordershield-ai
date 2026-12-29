package com.ordershield.agent.tools;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-request execution context shared between OrderResolutionAgent and @Tool callbacks.
 */
public final class AgentToolContext {

    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();

    private AgentToolContext() {
    }

    public static void recordToolCall(String toolName) {
        Scope scope = CURRENT.get();
        if (scope != null) {
            scope.toolCalls().add(toolName);
        }
    }

    public static void set(String sessionId, String requestedBy) {
        set(sessionId, requestedBy, null, null, false);
    }

    public static void set(String sessionId, String requestedBy, String idempotencyKey,
                           String orderId, boolean noReturnRequested) {
        CURRENT.set(new Scope(sessionId, requestedBy, idempotencyKey, orderId, noReturnRequested,
                new ArrayList<>(), new ArrayList<>()));
    }

    public static Scope current() {
        Scope scope = CURRENT.get();
        return scope != null
                ? scope
                : new Scope("mcp-or-anonymous", "system@ordershield.ai", null, null, false,
                        new ArrayList<>(), new ArrayList<>());
    }

    /** The model may only touch the order named in the authenticated request. */
    public static void requireOrder(String orderId) {
        Scope scope = CURRENT.get();
        if (scope != null && scope.orderId() != null && !scope.orderId().equals(orderId)) {
            throw new IllegalArgumentException("Tool call rejected: order does not match this request.");
        }
    }

    public static void recordTicketId(String ticketId) {
        Scope scope = CURRENT.get();
        if (scope != null && ticketId != null) {
            scope.createdTicketIds().add(ticketId);
        }
    }

    public static void clear() {
        CURRENT.remove();
    }

    public record Scope(
            String sessionId,
            String requestedBy,
            String idempotencyKey,
            String orderId,
            boolean noReturnRequested,
            List<String> createdTicketIds,
            List<String> toolCalls) {
    }
}
