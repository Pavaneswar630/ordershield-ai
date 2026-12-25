package com.ordershield.saga.domain;

import java.time.Instant;

public record RefundLedgerEntry(
        String ledgerId,
        String orderId,
        String ticketId,
        String entryType,
        long amountPaise,
        String currency,
        String idempotencyKey,
        String executedBy,
        String notes,
        Instant createdAt
) {
    public String amountFormatted() {
        return MoneyPaise.ofPaise(amountPaise).formatInr();
    }
}
