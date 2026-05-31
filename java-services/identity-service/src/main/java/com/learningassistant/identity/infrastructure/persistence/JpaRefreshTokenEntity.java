package com.learningassistant.identity.infrastructure.persistence;

import com.learningassistant.identity.domain.RefreshTokenSession;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "identity_refresh_tokens")
public class JpaRefreshTokenEntity {
    @Id
    @Column(name = "token_jti", nullable = false, length = 120)
    private String tokenJti;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "token_hash", nullable = false, length = 128)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    static JpaRefreshTokenEntity fromDomain(RefreshTokenSession session) {
        JpaRefreshTokenEntity entity = new JpaRefreshTokenEntity();
        entity.tokenJti = session.tokenJti();
        entity.userId = session.userId();
        entity.tokenHash = session.tokenHash();
        entity.expiresAt = session.expiresAt();
        entity.revokedAt = session.revokedAt();
        entity.createdAt = session.createdAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    RefreshTokenSession toDomain() {
        return new RefreshTokenSession(tokenJti, userId, tokenHash, expiresAt, revokedAt, createdAt);
    }

    void revoke(Instant revokedAt) {
        this.revokedAt = revokedAt;
    }
}
