package com.ordershield.agent.model;

import java.util.List;

public record DisputeRequest(
        String orderId,
        String sessionId,
        String message,
        String categoryOverride,
        Long requestedRefundPaise,
        boolean noReturnRequested,
        String idempotencyKey
) {
    public DisputeRequest(
            String orderId,
            String sessionId,
            String message,
            String categoryOverride,
            Long requestedRefundPaise,
            boolean noReturnRequested) {
        this(orderId, sessionId, message, categoryOverride, requestedRefundPaise, noReturnRequested, null);
    }
}
