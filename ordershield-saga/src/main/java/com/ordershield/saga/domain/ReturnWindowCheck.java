package com.ordershield.saga.domain;

import java.time.Instant;

public record ReturnWindowCheck(
        String orderId,
        Marketplace marketplace,
        boolean delivered,
        boolean withinWindow,
        int returnWindowDays,
        long daysSinceDelivery,
        long daysRemaining,
        Instant deliveredAt,
        Instant windowExpiresAt,
        String explanation
) {
}
