package com.ordershield.agent.model;

import java.util.List;

public record DisputeRequest(
        String orderId,
        String sessionId,
        String message,
        String categoryOverride,
        Long requestedRefundPaise,
        boolean noReturnRequested
) {
}
