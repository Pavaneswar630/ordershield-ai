package com.ordershield.saga.domain;

import java.time.Instant;
import java.util.List;

public record OrderTimeline(
        OrderRecord order,
        List<SagaEventRecord> sagaEvents,
        List<ResolutionTicket> tickets,
        List<RefundLedgerEntry> ledgerEntries,
        ReturnWindowCheck returnWindow,
        Instant generatedAt
) {
}
