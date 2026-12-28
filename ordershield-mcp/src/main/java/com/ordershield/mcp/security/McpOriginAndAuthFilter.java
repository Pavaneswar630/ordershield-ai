package com.ordershield.mcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Protects the Spring AI 2.1 MODERN MCP endpoint (/mcp):
 * 1. Validates Origin header against an explicit allowlist (DNS-rebinding / CSRF protection).
 * 2. Requires either an authenticated Spring Security principal (SUPPORT_AGENT / OPS_LEAD)
 *    OR a valid X-MCP-API-Key header matching app.mcp.api-key using constant-time comparison.
 */
@Component
public class McpOriginAndAuthFilter extends OncePerRequestFilter {

    private final String mcpEndpoint;
    private final Set<String> allowedOrigins;
    private final String configuredApiKey;

    public McpOriginAndAuthFilter(
            @Value("${spring.ai.mcp.server.modern.mcp-endpoint:/mcp}") String mcpEndpoint,
            @Value("${app.mcp.allowed-origins:}") String allowedOriginsCsv,
            @Value("${app.mcp.api-key:}") String configuredApiKey) {
        this.mcpEndpoint = mcpEndpoint;
        this.allowedOrigins = Arrays.stream(allowedOriginsCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        this.configuredApiKey = configuredApiKey;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !(path.equals(mcpEndpoint) || path.startsWith(mcpEndpoint + "/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        // 1. Require an allowlisted Origin on every MCP request, including preflight.
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank() || !allowedOrigins.contains(origin.trim())) {
            writeJsonError(response, HttpStatus.FORBIDDEN, "MCP requires an allowlisted Origin header.");
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        // 2. Allow already-authenticated privileged JWT principal (SUPPORT_AGENT / OPS_LEAD)
        Authentication existing = SecurityContextHolder.getContext().getAuthentication();
        if (existing != null && existing.isAuthenticated()) {
            boolean privileged = existing.getAuthorities().stream()
                    .anyMatch(a -> a.getAuthority().equals("ROLE_SUPPORT_AGENT") || a.getAuthority().equals("ROLE_OPS_LEAD"));
            if (privileged) {
                filterChain.doFilter(request, response);
                return;
            }
            writeJsonError(response, HttpStatus.FORBIDDEN, "MCP requires SUPPORT_AGENT or OPS_LEAD role.");
            return;
        }

        // 3. Otherwise require constant-time verified X-MCP-API-Key
        String suppliedKey = request.getHeader("X-MCP-API-Key");
        if (configuredApiKey != null && !configuredApiKey.isBlank()
                && suppliedKey != null && constantTimeEquals(configuredApiKey, suppliedKey)) {
            var auth = new UsernamePasswordAuthenticationToken(
                    "mcp-service@ordershield.ai",
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_SUPPORT_AGENT"))
            );
            SecurityContextHolder.getContext().setAuthentication(auth);
            filterChain.doFilter(request, response);
            return;
        }

        writeJsonError(response, HttpStatus.UNAUTHORIZED,
                "MCP authentication required. Supply Authorization Bearer JWT (SUPPORT_AGENT/OPS_LEAD) or X-MCP-API-Key.");
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static void writeJsonError(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"" + message.replace("\"", "'") + "\"}");
    }
}
