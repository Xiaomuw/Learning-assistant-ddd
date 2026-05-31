package com.learningassistant.identity.domain;

import java.time.Instant;

public record RegisterCodeChallenge(
        String id,
        String email,
        String codeHash,
        Instant expiresAt,
        Instant consumedAt,
        Instant createdAt
) {
    public boolean activeAt(Instant now) {
        return consumedAt == null && expiresAt.isAfter(now);
    }
}
