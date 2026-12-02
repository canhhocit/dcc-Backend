package com.dcc.auth.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

@Service
public class JwtTokenService {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenService.class);
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();
    private static final String HEADER_B64 = B64_URL_ENC.encodeToString(
            "{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final ObjectMapper objectMapper;
    private final byte[] secretKey;
    private final long ttlSeconds;

    public JwtTokenService(
            ObjectMapper objectMapper,
            @Value("${dcc.auth.jwt-secret:}") String explicitSecret,
            @Value("${dcc.auth.jwt-secret-file:./data/.dcc-jwt.key}") String secretFile,
            @Value("${dcc.auth.token-ttl-seconds:604800}") long ttlSeconds
    ) {
        this.objectMapper = objectMapper;
        this.secretKey = loadOrGenerateSecret(explicitSecret, secretFile);
        this.ttlSeconds = Math.max(300L, ttlSeconds);
    }

    public String issueToken(UserPrincipal principal) {
        try {
            long now = Instant.now().getEpochSecond();
            Map<String, Object> claims = Map.of(
                    "sub", principal.id(),
                    "username", principal.username(),
                    "role", principal.role(),
                    "iat", now,
                    "exp", now + ttlSeconds
            );
            String payloadB64 = B64_URL_ENC.encodeToString(
                    objectMapper.writeValueAsString(claims).getBytes(StandardCharsets.UTF_8));
            String signingInput = HEADER_B64 + "." + payloadB64;
            String sigB64 = B64_URL_ENC.encodeToString(hmacSha256(signingInput));
            return signingInput + "." + sigB64;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to issue JWT token", ex);
        }
    }

    public UserPrincipal verify(String token) {
        if (token == null || token.isBlank()) return null;
        String[] parts = token.trim().split("\\.");
        if (parts.length != 3) return null;
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] actualSig = B64_URL_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return null;
            }
            byte[] payloadBytes = B64_URL_DEC.decode(parts[1]);
            Map<String, Object> claims = objectMapper.readValue(payloadBytes, new TypeReference<>() {});
            Object expObj = claims.get("exp");
            long exp = expObj instanceof Number n ? n.longValue() : 0L;
            if (exp <= Instant.now().getEpochSecond()) {
                return null;
            }
            String id = String.valueOf(claims.get("sub"));
            String username = String.valueOf(claims.get("username"));
            String role = String.valueOf(claims.getOrDefault("role", "USER"));
            if (id.isBlank() || "null".equals(id) || username.isBlank() || "null".equals(username)) {
                return null;
            }
            return new UserPrincipal(id, username, role);
        } catch (Exception ex) {
            return null;
        }
    }

    private byte[] hmacSha256(String input) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secretKey, "HmacSHA256"));
        return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] loadOrGenerateSecret(String explicitSecret, String secretFile) {
        if (explicitSecret != null && !explicitSecret.isBlank()) {
            return explicitSecret.trim().getBytes(StandardCharsets.UTF_8);
        }
        try {
            Path path = Path.of(secretFile);
            if (Files.exists(path)) {
                String encoded = Files.readString(path, StandardCharsets.UTF_8).trim();
                if (!encoded.isBlank()) {
                    return Base64.getDecoder().decode(encoded);
                }
            }
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            Files.writeString(path, Base64.getEncoder().encodeToString(generated), StandardCharsets.UTF_8);
            log.info("Generated and persisted new 256-bit JWT signing key at {}", path.toAbsolutePath());
            return generated;
        } catch (Exception ex) {
            log.warn("Unable to persist JWT signing key ({}), falling back to ephemeral key", ex.getMessage());
            byte[] fallback = new byte[32];
            new SecureRandom().nextBytes(fallback);
            return fallback;
        }
    }
}
