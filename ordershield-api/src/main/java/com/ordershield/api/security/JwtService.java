package com.ordershield.api.security;

import com.ordershield.saga.domain.UserRole;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Lightweight, zero-extra-dependency HS256 JWT service using JCA HmacSHA256.
 * Minimizes heap footprint for 512 MB Render containers.
 */
@Service
public class JwtService {

    private static final String ISSUER = "ordershield-ai";
    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final byte[] secretBytes;
    private final long ttlSeconds;
    private final JsonMapper jsonMapper;

    public JwtService(
            @Value("${app.security.jwt-secret:ordershield-local-dev-secret-change-me-32-bytes-minimum}") String secret,
            @Value("${app.security.jwt-ttl-seconds:28800}") long ttlSeconds,
            JsonMapper jsonMapper) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("JWT_SECRET must be at least 32 bytes for HS256.");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = ttlSeconds;
        this.jsonMapper = jsonMapper;
    }

    public String issueToken(String userId, String email, String fullName, UserRole role) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("sub", email);
        claims.put("uid", userId);
        claims.put("name", fullName);
        claims.put("role", role.name());
        claims.put("iat", now);
        claims.put("exp", now + ttlSeconds);

        String headerPart = B64_ENC.encodeToString(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
        String payloadPart = B64_ENC.encodeToString(jsonMapper.writeValueAsString(claims).getBytes(StandardCharsets.UTF_8));
        String signingInput = headerPart + "." + payloadPart;
        String sigPart = B64_ENC.encodeToString(hmacSha256(signingInput));
        return signingInput + "." + sigPart;
    }

    public Optional<JwtPrincipal> parseAndVerify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }

        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] suppliedSig = B64_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, suppliedSig)) {
                return Optional.empty();
            }

            Map<String, Object> header = jsonMapper.readValue(B64_DEC.decode(parts[0]), MAP_TYPE);
            if (!"HS256".equals(header.get("alg"))) {
                return Optional.empty();
            }

            Map<String, Object> claims = jsonMapper.readValue(B64_DEC.decode(parts[1]), MAP_TYPE);
            if (!ISSUER.equals(claims.get("iss"))) {
                return Optional.empty();
            }
            long exp = ((Number) claims.get("exp")).longValue();
            if (Instant.now().getEpochSecond() >= exp) {
                return Optional.empty();
            }

            return Optional.of(new JwtPrincipal(
                    String.valueOf(claims.get("uid")),
                    String.valueOf(claims.get("sub")),
                    String.valueOf(claims.get("name")),
                    UserRole.valueOf(String.valueOf(claims.get("role")))
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private byte[] hmacSha256(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretBytes, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed computing HS256 JWT signature", ex);
        }
    }

    public record JwtPrincipal(String userId, String email, String fullName, UserRole role) {
    }
}
