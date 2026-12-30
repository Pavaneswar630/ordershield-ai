package com.ordershield.eval;

import com.ordershield.saga.domain.ActionType;
import com.ordershield.saga.domain.Marketplace;
import com.ordershield.saga.domain.OrderItemRecord;
import com.ordershield.saga.domain.OrderRecord;
import com.ordershield.saga.domain.OrderStatus;
import com.ordershield.saga.domain.ResolutionTicket;
import com.ordershield.saga.domain.RiskTier;
import com.ordershield.saga.domain.SagaStatus;
import com.ordershield.saga.domain.TicketStatus;
import com.ordershield.saga.exception.InvalidStateTransitionException;
import com.ordershield.saga.service.ApprovalGateService;
import com.ordershield.saga.service.IdempotencyService;
import com.ordershield.saga.service.OrderQueryService;
import com.ordershield.saga.service.RiskPolicyEvaluator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("eval")
class RefundEligibilityGateTest {

    @Test
    void expiredReturnIsRejectedAndClaimMarkedFailed() {
        OrderRecord expiredOrder = order(0L, Instant.now().minus(Duration.ofDays(8)), true, 100_000L);
        OrderQueryService queryService = mock(OrderQueryService.class);
        when(queryService.lockOrder(expiredOrder.orderId())).thenReturn(expiredOrder);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        ApprovalGateService service = service(queryService, idempotencyService);

        assertThatThrownBy(() -> service.submitAction(
                expiredOrder.orderId(), "session", "agent@example.com",
                ActionType.STANDARD_REFUND, 50_000L, true, List.of(), "late return", "attempt-1"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("return window has expired");

        verify(queryService).lockOrder(expiredOrder.orderId());
        verifyClaimFailed(idempotencyService, "SUBMIT_STANDARD_REFUND",
                "ORD-TEST-1|STANDARD_REFUND|50000|true");
    }

    @Test
    void noReturnApprovalCannotBypassItemEligibilityAndClaimIsMarkedFailed() {
        OrderRecord ineligibleOrder = order(0L, Instant.now().minus(Duration.ofDays(1)), false, 100_000L);
        OrderQueryService queryService = mock(OrderQueryService.class);
        when(queryService.lockOrder(ineligibleOrder.orderId())).thenReturn(ineligibleOrder);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        ApprovalGateService service = service(queryService, idempotencyService);

        assertThatThrownBy(() -> service.submitAction(
                ineligibleOrder.orderId(), "session", "agent@example.com",
                ActionType.NO_RETURN_REFUND, 50_000L, false, List.of(), "no return", "attempt-2"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("no refundable items remain");

        verifyClaimFailed(idempotencyService, "SUBMIT_NO_RETURN_REFUND",
                "ORD-TEST-1|NO_RETURN_REFUND|50000|false");
    }

    @Test
    void cumulativeOrderBalanceRejectsAnOverCapAttempt() {
        OrderRecord partiallyRefundedOrder = order(99_000L, Instant.now().minus(Duration.ofDays(1)), true, 100_000L);
        OrderQueryService queryService = mock(OrderQueryService.class);
        when(queryService.lockOrder(partiallyRefundedOrder.orderId())).thenReturn(partiallyRefundedOrder);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        ApprovalGateService service = service(queryService, idempotencyService);

        assertThatThrownBy(() -> service.submitAction(
                partiallyRefundedOrder.orderId(), "session", "agent@example.com",
                ActionType.STANDARD_REFUND, 2_000L, true, List.of(), "over the cap", "attempt-3"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("exceeds refundable balance");

        verify(queryService).lockOrder(partiallyRefundedOrder.orderId());
        verifyClaimFailed(idempotencyService, "SUBMIT_STANDARD_REFUND",
                "ORD-TEST-1|STANDARD_REFUND|2000|true");
    }

    @Test
    void idempotentRetryReturnsPriorResultAfterBalanceHasBeenConsumed() throws Exception {
        OrderRecord fullyRefundedOrder = order(100_000L, Instant.now().minus(Duration.ofDays(1)), true, 100_000L);
        OrderQueryService queryService = mock(OrderQueryService.class);
        when(queryService.lockOrder(fullyRefundedOrder.orderId())).thenReturn(fullyRefundedOrder);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        when(idempotencyService.claimOrGetPrevious(anyString(), anyString(), anyString()))
                .thenReturn(java.util.Optional.of("previous-result"));
        JsonMapper jsonMapper = mock(JsonMapper.class);
        ResolutionTicket previousTicket = new ResolutionTicket(
                "TKT-1", fullyRefundedOrder.orderId(), "session", "agent@example.com",
                ActionType.STANDARD_REFUND, RiskTier.AUTO_SAFE, TicketStatus.AUTO_EXECUTED,
                100_000L, true, List.of(), "completed", "key", null, null, null, Instant.now(), Instant.now());
        when(jsonMapper.readValue("previous-result", ResolutionTicket.class)).thenReturn(previousTicket);

        ApprovalGateService service = new ApprovalGateService(
                mock(JdbcTemplate.class), queryService, new RiskPolicyEvaluator(), idempotencyService, jsonMapper);

        ResolutionTicket result = service.submitAction(
                fullyRefundedOrder.orderId(), "session", "agent@example.com",
                ActionType.STANDARD_REFUND, 100_000L, true, List.of(), "retry", "same-attempt");

        assertThat(result).isSameAs(previousTicket);
        verify(idempotencyService, times(1)).claimOrGetPrevious(anyString(), anyString(), anyString());
    }

    private static ApprovalGateService service(
            OrderQueryService queryService,
            IdempotencyService idempotencyService) {
        return new ApprovalGateService(
                mock(JdbcTemplate.class),
                queryService, new RiskPolicyEvaluator(), idempotencyService, null);
    }

    private static void verifyClaimFailed(
            IdempotencyService idempotencyService,
            String operation,
            String canonicalPayload) {
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(idempotencyService).claimOrGetPrevious(
                keyCaptor.capture(), eq(operation), eq(canonicalPayload));
        verify(idempotencyService).markFailed(keyCaptor.getValue());
    }

    private static OrderRecord order(long refunded, Instant deliveredAt, boolean returnEligible, long itemTotal) {
        return new OrderRecord(
                "ORD-TEST-1", "customer-1", Marketplace.AMAZON_IN,
                OrderStatus.DELIVERED, SagaStatus.COMPLETED, "INR",
                100_000L, 0L, 0L, 100_000L, refunded,
                null, null, false, false, null, deliveredAt, 7,
                Instant.now().minus(Duration.ofDays(10)), Instant.now(), 0L,
                List.of(new OrderItemRecord(
                        "ITEM-1", "ORD-TEST-1", "SKU-1", "Test item", "GENERAL",
                        1, itemTotal, itemTotal, "DELIVERED", "SHIPMENT_1",
                        returnEligible, false, null
                ))
        );
    }
}
