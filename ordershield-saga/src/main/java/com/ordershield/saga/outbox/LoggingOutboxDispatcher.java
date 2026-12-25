package com.ordershield.saga.outbox;

import com.ordershield.saga.domain.SagaEventRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Zero-broker default dispatcher for free-tier deployments (Render + Neon).
 * Marks outbox events published after recording audit telemetry.
 */
@Component
@ConditionalOnProperty(name = "app.saga.broker", havingValue = "outbox", matchIfMissing = true)
public class LoggingOutboxDispatcher implements SagaEventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(LoggingOutboxDispatcher.class);

    @Override
    public void dispatch(SagaEventRecord event) {
        log.info("Outbox dispatched eventId={} orderId={} type={} step={} status={} amount={}",
                event.eventId(), event.orderId(), event.eventType(),
                event.sagaStep(), event.status(), event.amountFormatted());
    }
}
