package com.ordershield.api.controller;

import com.ordershield.api.security.OrderAccessGuard;
import com.ordershield.agent.model.DisputeRequest;
import com.ordershield.agent.model.ResolutionPlan;
import com.ordershield.agent.service.OrderResolutionAgent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/disputes")
public class DisputeController {

    private final OrderResolutionAgent resolutionAgent;
    private final JdbcTemplate jdbcTemplate;
    private final OrderAccessGuard accessGuard;

    public DisputeController(OrderResolutionAgent resolutionAgent, JdbcTemplate jdbcTemplate,
                             OrderAccessGuard accessGuard) {
        this.resolutionAgent = resolutionAgent;
        this.jdbcTemplate = jdbcTemplate;
        this.accessGuard = accessGuard;
    }

    @PostMapping("/resolve")
    public ResolutionPlan resolve(
            @Valid @RequestBody ResolvePayload payload,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        accessGuard.check(payload.orderId(), authentication);
        String actor = authentication.getName();
        return resolutionAgent.resolve(
                new DisputeRequest(
                        payload.orderId(),
                        scopedSessionId(payload.sessionId(), authentication),
                        payload.message(),
                        payload.categoryOverride(),
                        payload.requestedRefundPaise(),
                        payload.noReturnRequested(),
                        idempotencyKey
                ),
                actor
        );
    }

    /**
     * Streams progress events (PII masking -> RAG policy lookup -> risk gate -> structured plan) over SSE.
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamResolution(
            @Valid @RequestBody ResolvePayload payload,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {

        accessGuard.check(payload.orderId(), authentication);
        String actor = authentication.getName();
        SseEmitter emitter = new SseEmitter(60_000L);

        CompletableFuture.runAsync(() -> {
            try {
                sendEvent(emitter, "stage", Map.of("step", "PII_MASKING", "message", "Redacting sensitive PII before model invocation..."));
                sendEvent(emitter, "stage", Map.of("step", "POLICY_RAG", "message", "Retrieving effective marketplace policies from pgvector..."));

                ResolutionPlan plan = resolutionAgent.resolve(
                        new DisputeRequest(
                                payload.orderId(),
                                scopedSessionId(payload.sessionId(), authentication),
                                payload.message(),
                                payload.categoryOverride(),
                                payload.requestedRefundPaise(),
                                payload.noReturnRequested(),
                                idempotencyKey
                        ),
                        actor
                );

                sendEvent(emitter, "stage", Map.of(
                        "step", "RISK_GATE",
                        "message", plan.requiresApproval()
                                ? "Routed to OPS_LEAD Approval Queue (" + plan.approvalTicketId() + ")"
                                : "Risk gate cleared: " + plan.riskTier()
                ));
                sendEvent(emitter, "plan", plan);
                sendEvent(emitter, "done", Map.of("status", "COMPLETED"));
                emitter.complete();
            } catch (Exception ex) {
                try {
                    sendEvent(emitter, "error", Map.of("error", ex.getMessage() == null ? "Resolution error" : ex.getMessage()));
                } catch (IOException ignored) {
                }
                emitter.completeWithError(ex);
            }
        });

        return emitter;
    }

    @GetMapping("/sessions/{sessionId}")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'OPS_LEAD')")
    public List<Map<String, Object>> getSessionEvents(@PathVariable String sessionId) {
        return jdbcTemplate.queryForList(
                """
                SELECT seq, id, session_id, "timestamp", event_type, message_type, payload, synthetic, archived
                FROM AI_SESSION_EVENT
                WHERE session_id = ?
                ORDER BY seq ASC
                LIMIT 100
                """,
                sessionId
        );
    }

    /** Keeps one customer from reading or extending another customer's chat memory. */
    private String scopedSessionId(String sessionId, Authentication authentication) {
        if (sessionId == null || sessionId.isBlank()) {
            return sessionId;
        }
        // Hashed to a fixed length because resolution_tickets.session_id is VARCHAR(128).
        String key = authentication.getName() + "|" + sessionId.trim();
        return "sess-" + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private void sendEvent(SseEmitter emitter, String name, Object data) throws IOException {
        emitter.send(SseEmitter.event().name(name).data(data));
    }

    public record ResolvePayload(
            @NotBlank String orderId,
            String sessionId,
            @NotBlank String message,
            String categoryOverride,
            @Positive Long requestedRefundPaise,
            boolean noReturnRequested
    ) {}
}
