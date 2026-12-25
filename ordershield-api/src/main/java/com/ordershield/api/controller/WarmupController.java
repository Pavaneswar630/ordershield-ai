package com.ordershield.api.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * Lightweight endpoint used by the React frontend cold-start banner
 * to detect when a Render free-tier container has woken up.
 */
@RestController
@RequestMapping("/api/health")
public class WarmupController {

    private final JdbcTemplate jdbcTemplate;
    private final String sagaBroker;
    private final boolean geminiConfigured;

    public WarmupController(
            JdbcTemplate jdbcTemplate,
            @Value("${app.saga.broker:outbox}") String sagaBroker,
            @Value("${GEMINI_API_KEY:}") String geminiKey) {
        this.jdbcTemplate = jdbcTemplate;
        this.sagaBroker = sagaBroker;
        this.geminiConfigured = StringUtils.hasText(geminiKey);
    }

    @GetMapping("/warmup")
    public Map<String, Object> warmup() {
        Integer orders = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        Integer pendingApprovals = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM resolution_tickets WHERE status = 'PENDING_APPROVAL'", Integer.class);
        return Map.of(
                "status", "READY",
                "service", "OrderShield AI",
                "sagaBroker", sagaBroker,
                "aiMode", geminiConfigured ? "GEMINI_2_5_FLASH" : "POLICY_FALLBACK_NO_GEMINI_KEY",
                "seededOrders", orders == null ? 0 : orders,
                "pendingApprovals", pendingApprovals == null ? 0 : pendingApprovals,
                "timestamp", Instant.now().toString()
        );
    }
}
