package com.ordershield.saga.domain;

import java.time.Instant;

public record SagaEventRecord(
        String eventId,
        String orderId,
        String eventType,
        String sagaStep,
        String status,
        long amountPaise,
        String payloadJson,
        String errorReason,
        OutboxState outboxState,
        int attempts,
        Instant nextAttemptAt,
        Instant publishedAt,
        Instant createdAt
) {
    public String amountFormatted() {
        return MoneyPaise.ofPaise(Math.max(0L, amountPaise)).formatInr();
    }
}
