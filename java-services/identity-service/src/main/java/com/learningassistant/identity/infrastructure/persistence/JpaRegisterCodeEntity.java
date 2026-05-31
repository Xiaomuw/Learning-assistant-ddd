package com.learningassistant.identity.infrastructure.persistence;

import com.learningassistant.identity.domain.RegisterCodeChallenge;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "identity_register_codes")
public class JpaRegisterCodeEntity {
    @Id
    @Column(nullable = false, length = 100)
    private String id;

    @Column(nullable = false, length = 320)
    private String email;

    @Column(name = "code_hash", nullable = false, length = 128)
    private String codeHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    static JpaRegisterCodeEntity fromDomain(RegisterCodeChallenge challenge) {
        JpaRegisterCodeEntity entity = new JpaRegisterCodeEntity();
        entity.id = challenge.id();
        entity.email = challenge.email();
        entity.codeHash = challenge.codeHash();
        entity.expiresAt = challenge.expiresAt();
        entity.consumedAt = challenge.consumedAt();
        entity.createdAt = challenge.createdAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    RegisterCodeChallenge toDomain() {
        return new RegisterCodeChallenge(id, email, codeHash, expiresAt, consumedAt, createdAt);
    }

    void consume() {
        consumedAt = Instant.now();
    }
}
