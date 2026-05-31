package com.learningassistant.identity.domain;

import java.time.Instant;

public record RefreshTokenSession(
        String tokenJti,
        String userId,
        String tokenHash,
        Instant expiresAt,
        Instant revokedAt,
        Instant createdAt
) {
    public boolean activeAt(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }
}
