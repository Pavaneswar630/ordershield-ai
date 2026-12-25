package com.ordershield.saga.outbox;

import com.ordershield.saga.domain.OutboxState;
import com.ordershield.saga.domain.SagaEventRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Transactional Outbox Poller using PostgreSQL FOR UPDATE SKIP LOCKED.
 * Runs safely with zero external broker on free-tier deployments.
 */
@Component
public class SagaOutboxPoller {

    private static final Logger log = LoggerFactory.getLogger(SagaOutboxPoller.class);
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcTemplate jdbcTemplate;
    private final SagaEventDispatcher dispatcher;
    private final boolean enabled;

    public SagaOutboxPoller(
            JdbcTemplate jdbcTemplate,
            SagaEventDispatcher dispatcher,
            @Value("${app.saga.outbox.poll-enabled:true}") boolean enabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.dispatcher = dispatcher;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${app.saga.outbox.poll-interval-ms:5000}")
    @Transactional
    public void pollAndPublish() {
        if (!enabled) {
            return;
        }
        List<SagaEventRecord> batch = jdbcTemplate.query(
                """
                SELECT * FROM saga_events
                WHERE outbox_state = 'PENDING' AND next_attempt_at <= NOW()
                ORDER BY created_at ASC
                LIMIT 20
                FOR UPDATE SKIP LOCKED
                """,
                (rs, rowNum) -> new SagaEventRecord(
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
                )
        );

        for (SagaEventRecord event : batch) {
            try {
                dispatcher.dispatch(event);
                jdbcTemplate.update(
                        """
                        UPDATE saga_events
                        SET outbox_state = 'PUBLISHED', published_at = NOW(), attempts = attempts + 1
                        WHERE event_id = ?
                        """,
                        event.eventId()
                );
            } catch (Exception ex) {
                int nextAttempts = event.attempts() + 1;
                String nextState = nextAttempts >= MAX_ATTEMPTS ? "DEAD_LETTER" : "PENDING";
                long backoffSeconds = Math.min(300L, 1L << Math.min(nextAttempts, 8));
                jdbcTemplate.update(
                        """
                        UPDATE saga_events
                        SET outbox_state = ?, attempts = ?, error_reason = ?,
                            next_attempt_at = NOW() + make_interval(secs => ?)
                        WHERE event_id = ?
                        """,
                        nextState, nextAttempts, ex.getMessage(), (int) backoffSeconds, event.eventId()
                );
                log.warn("Failed dispatching outbox event {} (attempt {} -> {}): {}",
                        event.eventId(), nextAttempts, nextState, ex.getMessage());
            }
        }
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
