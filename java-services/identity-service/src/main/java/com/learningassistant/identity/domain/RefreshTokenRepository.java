package com.learningassistant.identity.domain;

import java.time.Instant;
import java.util.Optional;

public interface RefreshTokenRepository {
    void save(RefreshTokenSession session);

    Optional<RefreshTokenSession> findByTokenJti(String tokenJti);

    void revokeByTokenJti(String tokenJti, Instant revokedAt);

    void revokeAllForUser(String userId, Instant revokedAt);
}
