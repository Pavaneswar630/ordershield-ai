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

    public static void set(String sessionId, String requestedBy) {
        CURRENT.set(new Scope(sessionId, requestedBy, new ArrayList<>()));
    }

    public static Scope current() {
        Scope scope = CURRENT.get();
        return scope != null ? scope : new Scope("mcp-or-anonymous", "system@ordershield.ai", new ArrayList<>());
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

    public record Scope(String sessionId, String requestedBy, List<String> createdTicketIds) {
    }
}
