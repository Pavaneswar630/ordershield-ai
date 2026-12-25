package com.ordershield.saga.service;

import com.ordershield.saga.exception.IdempotencyConflictException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Idempotency coordinator backed by a PostgreSQL UNIQUE primary key constraint
 * with an optional Redis fast-path when app.redis.enabled=true.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final Duration REDIS_TTL = Duration.ofHours(24);

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final boolean redisEnabled;

    public IdempotencyService(
            JdbcTemplate jdbcTemplate,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            @Value("${app.redis.enabled:false}") boolean redisEnabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisEnabled = redisEnabled;
        this.redisTemplate = redisEnabled ? redisTemplateProvider.getIfAvailable() : null;
    }

    /**
     * Attempts to claim an idempotency key atomically.
     * Returns Optional.empty() when freshly claimed by this caller.
     * Returns Optional.of(previousResponseJson) if already completed with matching request hash.
     */
    public Optional<String> claimOrGetPrevious(String key, String operation, String canonicalPayload) {
        String requestHash = sha256(canonicalPayload);

        if (redisEnabled && redisTemplate != null) {
            try {
                String cached = redisTemplate.opsForValue().get(redisKey(key));
                if (cached != null) {
                    return Optional.of(cached);
                }
            } catch (Exception ex) {
                log.warn("Redis idempotency fast-path unavailable for key={}: {}", key, ex.getMessage());
            }
        }

        int inserted = jdbcTemplate.update(
                """
                INSERT INTO idempotency_keys (idempotency_key, operation, request_hash, status)
                VALUES (?, ?, ?, 'IN_PROGRESS')
                ON CONFLICT (idempotency_key) DO NOTHING
                """,
                key, operation, requestHash
        );

        if (inserted == 1) {
            return Optional.empty();
        }

        var existing = jdbcTemplate.query(
                "SELECT request_hash, status, response_json FROM idempotency_keys WHERE idempotency_key = ?",
                (rs, rowNum) -> new ExistingRecord(
                        rs.getString("request_hash"),
                        rs.getString("status"),
                        rs.getString("response_json")
                ),
                key
        );

        if (existing.isEmpty()) {
            throw new IdempotencyConflictException("Unable to verify idempotency key: " + key);
        }

        ExistingRecord rec = existing.getFirst();
        if (!rec.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency key '" + key + "' was already used with a different payload.");
        }
        if ("COMPLETED".equals(rec.status()) && rec.responseJson() != null) {
            return Optional.of(rec.responseJson());
        }
        throw new IdempotencyConflictException(
                "Operation for idempotency key '" + key + "' is currently " + rec.status() + ".");
    }

    public void markCompleted(String key, String responseJson) {
        jdbcTemplate.update(
                """
                UPDATE idempotency_keys
                SET status = 'COMPLETED', response_json = ?
                WHERE idempotency_key = ?
                """,
                responseJson, key
        );
        if (redisEnabled && redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(redisKey(key), responseJson, REDIS_TTL);
            } catch (Exception ex) {
                log.warn("Failed to populate Redis idempotency cache for key={}: {}", key, ex.getMessage());
            }
        }
    }

    public void markFailed(String key) {
        jdbcTemplate.update(
                "UPDATE idempotency_keys SET status = 'FAILED' WHERE idempotency_key = ?",
                key
        );
    }

    private String redisKey(String key) {
        return "ordershield:idem:" + key;
    }

    public static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record ExistingRecord(String requestHash, String status, String responseJson) {}
}
