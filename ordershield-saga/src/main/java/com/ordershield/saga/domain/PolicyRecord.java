package com.ordershield.saga.domain;

import java.time.LocalDate;

public record PolicyRecord(
        String policyId,
        Marketplace marketplace,
        String category,
        String title,
        String content,
        String version,
        LocalDate effectiveFrom,
        LocalDate effectiveUntil
) {
}
