package com.ordershield.saga.domain;

public record OrderItemRecord(
        String itemId,
        String orderId,
        String sku,
        String title,
        String category,
        int quantity,
        long unitPricePaise,
        long lineTotalPaise,
        String itemStatus,
        String shipmentGroup,
        boolean returnEligible,
        boolean openBoxVerified,
        String notes
) {
    public String lineTotalFormatted() {
        return MoneyPaise.ofPaise(lineTotalPaise).formatInr();
    }
}
