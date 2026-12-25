package com.ordershield.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded per-user / per-IP fixed-window rate limiter designed for low-RAM containers.
 */
@Component
public class RateLimitingFilter extends OncePerRequestFilter {

    private static final int MAX_BUCKETS = 2_000;
    private static final long WINDOW_SECONDS = 60L;

    private final int maxRequestsPerMinute;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimitingFilter(@Value("${app.rate-limit.requests-per-minute:60}") int maxRequestsPerMinute) {
        this.maxRequestsPerMinute = maxRequestsPerMinute;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.startsWith("/actuator/") || uri.equals("/api/health/warmup");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String key = resolveClientKey(request);
        long nowEpoch = Instant.now().getEpochSecond();

        if (buckets.size() > MAX_BUCKETS) {
            buckets.entrySet().removeIf(e -> nowEpoch - e.getValue().windowStart >= WINDOW_SECONDS);
        }

        Bucket bucket = buckets.compute(key, (k, existing) -> {
            if (existing == null || nowEpoch - existing.windowStart >= WINDOW_SECONDS) {
                return new Bucket(nowEpoch, new AtomicInteger(1));
            }
            existing.count.incrementAndGet();
            return existing;
        });

        int remaining = Math.max(0, maxRequestsPerMinute - bucket.count.get());
        response.setHeader("X-RateLimit-Limit", String.valueOf(maxRequestsPerMinute));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

        if (bucket.count.get() > maxRequestsPerMinute) {
            long retryAfter = Math.max(1L, WINDOW_SECONDS - (nowEpoch - bucket.windowStart));
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"Rate limit exceeded. Retry in " + retryAfter + "s.\"}");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private String resolveClientKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null) {
            return "user:" + auth.getName();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return "ip:" + forwarded.split(",")[0].trim();
        }
        return "ip:" + request.getRemoteAddr();
    }

    private record Bucket(long windowStart, AtomicInteger count) {}
}
