package com.learningassistant.identity.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class JwtTokenService {
    private static final String ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private final AuthApplicationProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public JwtTokenService(AuthApplicationProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = Clock.systemUTC();
    }

    public IssuedToken createAccessToken(String userId, String email) {
        Instant expiresAt = Instant.now(clock).plusSeconds(properties.accessTokenMinutes() * 60L);
        return new IssuedToken(encode(userId, email, "access", null, expiresAt), null, expiresAt);
    }

    public IssuedToken createRefreshToken(String userId, String email) {
        String jti = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now(clock).plusSeconds(properties.refreshTokenDays() * 24L * 60L * 60L);
        return new IssuedToken(encode(userId, email, "refresh", jti, expiresAt), jti, expiresAt);
    }

    public TokenClaims decode(String token, String expectedType) {
        String[] segments = String.valueOf(token == null ? "" : token).split("\\.");
        if (segments.length != 3) {
            throw IdentityApplicationException.unauthorized("无效或已过期的登录凭证");
        }
        String signedContent = segments[0] + "." + segments[1];
        String expectedSignature = sign(signedContent);
        if (!constantTimeEquals(expectedSignature, segments[2])) {
            throw IdentityApplicationException.unauthorized("无效或已过期的登录凭证");
        }
        Map<String, Object> claims = decodeJson(segments[1]);
        if (!expectedType.equals(String.valueOf(claims.get("type")))) {
            throw IdentityApplicationException.unauthorized("登录凭证类型不匹配");
        }
        long exp = longValue(claims.get("exp"));
        if (exp <= Instant.now(clock).getEpochSecond()) {
            throw IdentityApplicationException.unauthorized("无效或已过期的登录凭证");
        }
        String subject = String.valueOf(claims.getOrDefault("sub", "")).trim();
        if (subject.isBlank()) {
            throw IdentityApplicationException.unauthorized("登录凭证缺少用户信息");
        }
        return new TokenClaims(
                subject,
                String.valueOf(claims.getOrDefault("email", "")),
                expectedType,
                String.valueOf(claims.getOrDefault("jti", ""))
        );
    }

    private String encode(String userId, String email, String type, String jti, Instant expiresAt) {
        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT");
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", userId);
        claims.put("email", email);
        claims.put("type", type);
        if (jti != null) {
            claims.put("jti", jti);
        }
        claims.put("iat", Instant.now(clock).getEpochSecond());
        claims.put("exp", expiresAt.getEpochSecond());
        String signedContent = encodeJson(header) + "." + encodeJson(claims);
        return signedContent + "." + sign(signedContent);
    }

    private String encodeJson(Map<String, Object> payload) {
        try {
            return URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(payload));
        } catch (JsonProcessingException exc) {
            throw new IllegalStateException("JWT JSON serialization failed", exc);
        }
    }

    private Map<String, Object> decodeJson(String segment) {
        try {
            return objectMapper.readValue(URL_DECODER.decode(segment), new TypeReference<Map<String, Object>>() {});
        } catch (Exception exc) {
            throw IdentityApplicationException.unauthorized("无效或已过期的登录凭证");
        }
    }

    private String sign(String signedContent) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(properties.jwtSecret().getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return URL_ENCODER.encodeToString(mac.doFinal(signedContent.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exc) {
            throw new IllegalStateException("HS256 signing failed", exc);
        }
    }

    private boolean constantTimeEquals(String expected, String actual) {
        byte[] left = expected.getBytes(StandardCharsets.UTF_8);
        byte[] right = String.valueOf(actual).getBytes(StandardCharsets.UTF_8);
        return java.security.MessageDigest.isEqual(left, right);
    }

    private long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException exc) {
            throw IdentityApplicationException.unauthorized("无效或已过期的登录凭证");
        }
    }

    public record IssuedToken(String value, String jti, Instant expiresAt) {
    }
}
