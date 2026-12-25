package com.ordershield.saga.domain;

import java.time.Instant;
import java.util.List;

public record OrderRecord(
        String orderId,
        String customerId,
        Marketplace marketplace,
        OrderStatus orderStatus,
        SagaStatus sagaStatus,
        String currency,
        long subtotalPaise,
        long discountPaise,
        long shippingPaise,
        long totalPaise,
        long refundedPaise,
        String paymentRef,
        String shipmentTrackingId,
        boolean splitShipment,
        boolean openBoxDelivery,
        Instant promisedDeliveryAt,
        Instant deliveredAt,
        int returnWindowDays,
        Instant placedAt,
        Instant updatedAt,
        long version,
        List<OrderItemRecord> items
) {
    public MoneyPaise refundableBalance() {
        return MoneyPaise.ofPaise(Math.max(0L, Math.subtractExact(totalPaise, refundedPaise)));
    }

    public String totalFormatted() {
        return MoneyPaise.ofPaise(totalPaise).formatInr();
    }

    public String refundedFormatted() {
        return MoneyPaise.ofPaise(refundedPaise).formatInr();
    }

    public String refundableFormatted() {
        return refundableBalance().formatInr();
    }
}
