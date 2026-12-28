package com.ordershield.saga.service;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.Marketplace;
import com.ordershield.saga.domain.OrderItemRecord;
import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.OrderStatus;
import com.ordershield.saga.domain.OrderTimeline;
import com.ordershield.saga.domain.OutboxState;
import com.ordershield.saga.domain.PolicyRecord;
import com.ordershield.saga.domain.RefundLedgerEntry;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.ReturnWindowCheck;
import com.ordershield.saga.domain.RiskTier;
import com.ordershield.saga.domain.SagaEventRecord;
import com.ordershield.saga.domain.SagaStatus;
import com.ordershield.saga.domain.TicketStatus;
import com.ordershield.saga.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Service
public class OrderQueryService {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;

    public OrderQueryService(JdbcTemplate jdbcTemplate, JsonMapper jsonMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.jsonMapper = jsonMapper;
    }

    public List<OrderRecord> listOrders(Optional<String> customerId, Optional<String> sagaStatusFilter) {
        StringBuilder sql = new StringBuilder("SELECT * FROM orders WHERE 1=1");
        java.util.ArrayList<Object> params = new java.util.ArrayList<>();
        customerId.ifPresent(cid -> {
            sql.append(" AND customer_id = ?");
            params.add(cid);
        });
        sagaStatusFilter.ifPresent(st -> {
            sql.append(" AND saga_status = ?");
            params.add(st);
        });
        sql.append(" ORDER BY placed_at DESC");

        List<OrderRecord> orders = jdbcTemplate.query(
                sql.toString(),
                (rs, rowNum) -> mapOrder(rs, List.of()),
                params.toArray()
        );
        return orders.stream()
                .map(o -> new OrderRecord(
                        o.orderId(), o.customerId(), o.marketplace(), o.orderStatus(), o.sagaStatus(),
                        o.currency(), o.subtotalPaise(), o.discountPaise(), o.shippingPaise(),
                        o.totalPaise(), o.refundedPaise(), o.paymentRef(), o.shipmentTrackingId(),
                        o.splitShipment(), o.openBoxDelivery(), o.promisedDeliveryAt(), o.deliveredAt(),
                        o.returnWindowDays(), o.placedAt(), o.updatedAt(), o.version(),
                        findItemsByOrder(o.orderId())
                ))
                .toList();
    }

    public OrderRecord getOrder(String orderId) {
        List<OrderRecord> rows = jdbcTemplate.query(
                "SELECT * FROM orders WHERE order_id = ?",
                (rs, rowNum) -> mapOrder(rs, List.of()),
                orderId
        );
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Order not found: " + orderId);
        }
        OrderRecord o = rows.getFirst();
        return new OrderRecord(
                o.orderId(), o.customerId(), o.marketplace(), o.orderStatus(), o.sagaStatus(),
                o.currency(), o.subtotalPaise(), o.discountPaise(), o.shippingPaise(),
                o.totalPaise(), o.refundedPaise(), o.paymentRef(), o.shipmentTrackingId(),
                o.splitShipment(), o.openBoxDelivery(), o.promisedDeliveryAt(), o.deliveredAt(),
                o.returnWindowDays(), o.placedAt(), o.updatedAt(), o.version(),
                findItemsByOrder(orderId)
        );
    }

    public OrderRecord lockOrder(String orderId) {
        List<OrderRecord> rows = jdbcTemplate.query(
                "SELECT * FROM orders WHERE order_id = ? FOR UPDATE",
                (rs, rowNum) -> mapOrder(rs, List.of()),
                orderId
        );
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Order not found: " + orderId);
        }
        OrderRecord order = rows.getFirst();
        return new OrderRecord(
                order.orderId(), order.customerId(), order.marketplace(), order.orderStatus(), order.sagaStatus(),
                order.currency(), order.subtotalPaise(), order.discountPaise(), order.shippingPaise(),
                order.totalPaise(), order.refundedPaise(), order.paymentRef(), order.shipmentTrackingId(),
                order.splitShipment(), order.openBoxDelivery(), order.promisedDeliveryAt(), order.deliveredAt(),
                order.returnWindowDays(), order.placedAt(), order.updatedAt(), order.version(),
                findItemsByOrder(orderId)
        );
    }

    public List<OrderItemRecord> findItemsByOrder(String orderId) {
        return jdbcTemplate.query(
                "SELECT * FROM order_items WHERE order_id = ? ORDER BY shipment_group, item_id",
                (rs, rowNum) -> new OrderItemRecord(
                        rs.getString("item_id"),
                        rs.getString("order_id"),
                        rs.getString("sku"),
                        rs.getString("title"),
                        rs.getString("category"),
                        rs.getInt("quantity"),
                        rs.getLong("unit_price_paise"),
                        rs.getLong("line_total_paise"),
                        rs.getString("item_status"),
                        rs.getString("shipment_group"),
                        rs.getBoolean("return_eligible"),
                        rs.getBoolean("open_box_verified"),
                        rs.getString("notes")
                ),
                orderId
        );
    }

    public List<SagaEventRecord> inspectSagaEvents(String orderId) {
        getOrder(orderId);
        return jdbcTemplate.query(
                "SELECT * FROM saga_events WHERE order_id = ? ORDER BY created_at ASC",
                (rs, rowNum) -> mapSagaEvent(rs),
                orderId
        );
    }

    public List<ResolutionTicket> listTickets(Optional<TicketStatus> statusFilter) {
        if (statusFilter.isPresent()) {
            return jdbcTemplate.query(
                    "SELECT * FROM resolution_tickets WHERE status = ? ORDER BY created_at DESC",
                    (rs, rowNum) -> mapTicket(rs),
                    statusFilter.get().name()
            );
        }
        return jdbcTemplate.query(
                "SELECT * FROM resolution_tickets ORDER BY created_at DESC",
                (rs, rowNum) -> mapTicket(rs)
        );
    }

    public List<ResolutionTicket> listTicketsForOrder(String orderId) {
        return jdbcTemplate.query(
                "SELECT * FROM resolution_tickets WHERE order_id = ? ORDER BY created_at DESC",
                (rs, rowNum) -> mapTicket(rs),
                orderId
        );
    }

    public ResolutionTicket getTicket(String ticketId) {
        List<ResolutionTicket> rows = jdbcTemplate.query(
                "SELECT * FROM resolution_tickets WHERE ticket_id = ?",
                (rs, rowNum) -> mapTicket(rs),
                ticketId
        );
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Resolution ticket not found: " + ticketId);
        }
        return rows.getFirst();
    }

    public List<RefundLedgerEntry> listLedgerForOrder(String orderId) {
        return jdbcTemplate.query(
                "SELECT * FROM refund_ledger WHERE order_id = ? ORDER BY created_at DESC",
                (rs, rowNum) -> new RefundLedgerEntry(
                        rs.getString("ledger_id"),
                        rs.getString("order_id"),
                        rs.getString("ticket_id"),
                        rs.getString("entry_type"),
                        rs.getLong("amount_paise"),
                        rs.getString("currency"),
                        rs.getString("idempotency_key"),
                        rs.getString("executed_by"),
                        rs.getString("notes"),
                        toInstant(rs.getTimestamp("created_at"))
                ),
                orderId
        );
    }

    public ReturnWindowCheck verifyReturnWindow(String orderId) {
        OrderRecord order = getOrder(orderId);
        if (order.deliveredAt() == null) {
            boolean stuckSaga = order.sagaStatus() == SagaStatus.INVENTORY_RESERVE_FAILED
                    || order.orderStatus() == OrderStatus.STUCK_SAGA;
            String msg = stuckSaga
                    ? "Order has not shipped due to a stuck saga (INVENTORY_RESERVE_FAILED after PAYMENT_CAPTURED). Eligible for saga compensation review."
                    : "Order has not been delivered yet. Standard cancellation or SLA breach rules apply.";
            return new ReturnWindowCheck(
                    order.orderId(), order.marketplace(), false, false,
                    order.returnWindowDays(), 0L, order.returnWindowDays(), null, null, msg
            );
        }

        Instant expiresAt = order.deliveredAt().plus(Duration.ofDays(order.returnWindowDays()));
        Instant now = Instant.now();
        long daysSince = Math.max(0L, Duration.between(order.deliveredAt(), now).toDays());
        long daysRemaining = Math.max(0L, Duration.between(now, expiresAt).toDays());
        boolean within = !now.isAfter(expiresAt);

        String explanation = within
                ? String.format("Within %d-day return window (%d day(s) elapsed, %d day(s) remaining).",
                order.returnWindowDays(), daysSince, daysRemaining)
                : String.format("Outside %d-day return window (%d day(s) since delivery; expired %s).",
                order.returnWindowDays(), daysSince, expiresAt);

        return new ReturnWindowCheck(
                order.orderId(), order.marketplace(), true, within,
                order.returnWindowDays(), daysSince, daysRemaining, order.deliveredAt(), expiresAt, explanation
        );
    }

    public OrderTimeline getOrderTimeline(String orderId) {
        OrderRecord order = getOrder(orderId);
        return new OrderTimeline(
                order,
                inspectSagaEvents(orderId),
                listTicketsForOrder(orderId),
                listLedgerForOrder(orderId),
                verifyReturnWindow(orderId),
                Instant.now()
        );
    }

    public List<PolicyRecord> listPolicies() {
        return jdbcTemplate.query(
                "SELECT * FROM policy_catalog ORDER BY marketplace, category, policy_id",
                (rs, rowNum) -> new PolicyRecord(
                        rs.getString("policy_id"),
                        Marketplace.valueOf(rs.getString("marketplace")),
                        rs.getString("category"),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("version"),
                        rs.getObject("effective_from", LocalDate.class),
                        rs.getObject("effective_until", LocalDate.class)
                )
        );
    }

    private OrderRecord mapOrder(ResultSet rs, List<OrderItemRecord> items) throws SQLException {
        return new OrderRecord(
                rs.getString("order_id"),
                rs.getString("customer_id"),
                Marketplace.valueOf(rs.getString("marketplace")),
                OrderStatus.valueOf(rs.getString("order_status")),
                SagaStatus.valueOf(rs.getString("saga_status")),
                rs.getString("currency"),
                rs.getLong("subtotal_paise"),
                rs.getLong("discount_paise"),
                rs.getLong("shipping_paise"),
                rs.getLong("total_paise"),
                rs.getLong("refunded_paise"),
                rs.getString("payment_ref"),
                rs.getString("shipment_tracking_id"),
                rs.getBoolean("split_shipment"),
                rs.getBoolean("open_box_delivery"),
                toInstant(rs.getTimestamp("promised_delivery_at")),
                toInstant(rs.getTimestamp("delivered_at")),
                rs.getInt("return_window_days"),
                toInstant(rs.getTimestamp("placed_at")),
                toInstant(rs.getTimestamp("updated_at")),
                rs.getLong("version"),
                items
        );
    }

    private SagaEventRecord mapSagaEvent(ResultSet rs) throws SQLException {
        return new SagaEventRecord(
                rs.getString("event_id"),
                rs.getString("order_id"),
                rs.getString("event_type"),
                rs.getString("saga_step"),
                rs.getString("status"),
                rs.getLong("amount_paise"),
                rs.getString("payload_json"),
                rs.getString("error_reason"),
                OutboxState.valueOf(rs.getString("outbox_state")),
                rs.getInt("attempts"),
                toInstant(rs.getTimestamp("next_attempt_at")),
                toInstant(rs.getTimestamp("published_at")),
                toInstant(rs.getTimestamp("created_at"))
        );
    }

    public ResolutionTicket mapTicket(ResultSet rs) throws SQLException {
        List<String> citations = Collections.emptyList();
        String raw = rs.getString("policy_citations_json");
        if (raw != null && !raw.isBlank()) {
            try {
                citations = jsonMapper.readValue(raw, STRING_LIST);
            } catch (Exception ignored) {
                citations = List.of();
            }
        }
        return new ResolutionTicket(
                rs.getString("ticket_id"),
                rs.getString("order_id"),
                rs.getString("session_id"),
                rs.getString("requested_by"),
                ActionType.valueOf(rs.getString("action_type")),
                RiskTier.valueOf(rs.getString("risk_tier")),
                TicketStatus.valueOf(rs.getString("status")),
                rs.getLong("amount_paise"),
                rs.getBoolean("return_required"),
                citations,
                rs.getString("rationale"),
                rs.getString("idempotency_key"),
                rs.getString("reviewer_email"),
                rs.getString("reviewer_notes"),
                toInstant(rs.getTimestamp("decided_at")),
                toInstant(rs.getTimestamp("executed_at")),
                toInstant(rs.getTimestamp("created_at"))
        );
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
