package com.ordershield.saga.domain;

import java.time.Instant;
import java.util.List;

public record ResolutionTicket(
        String ticketId,
        String orderId,
        String sessionId,
        String requestedBy,
        ActionType actionType,
        RiskTier riskTier,
        TicketStatus status,
        long amountPaise,
        boolean returnRequired,
        List<String> policyCitations,
        String rationale,
        String idempotencyKey,
        String reviewerEmail,
        String reviewerNotes,
        Instant decidedAt,
        Instant executedAt,
        Instant createdAt
) {
    public String amountFormatted() {
        return MoneyPaise.ofPaise(amountPaise).formatInr();
    }
}
