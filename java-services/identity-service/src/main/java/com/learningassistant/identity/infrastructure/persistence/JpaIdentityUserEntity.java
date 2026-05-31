package com.learningassistant.identity.infrastructure.persistence;

import com.learningassistant.identity.domain.IdentityUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "identity_users")
public class JpaIdentityUserEntity {
    @Id
    @Column(nullable = false, length = 100)
    private String id;

    @Column(nullable = false, length = 320, unique = true)
    private String email;

    @Column(name = "display_name", nullable = false, length = 120)
    private String displayName;

    @Column(name = "agent_style_name", nullable = false, length = 120)
    private String agentStyleName = "";

    @Column(name = "agent_style_prompt", nullable = false)
    private String agentStylePrompt = "";

    @Column(name = "onboarding_completed", nullable = false)
    private boolean onboardingCompleted;

    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "wechat_openid", length = 160, unique = true)
    private String wechatOpenid;

    @Column(name = "wechat_unionid", length = 160)
    private String wechatUnionid;

    @Column(nullable = false, length = 30)
    private String status = "active";

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    static JpaIdentityUserEntity fromDomain(IdentityUser user) {
        JpaIdentityUserEntity entity = new JpaIdentityUserEntity();
        entity.id = user.id();
        entity.email = user.email();
        entity.displayName = user.displayName() == null || user.displayName().isBlank() ? "学习者" : user.displayName();
        entity.agentStyleName = user.agentStyleName() == null ? "" : user.agentStyleName();
        entity.agentStylePrompt = user.agentStylePrompt() == null ? "" : user.agentStylePrompt();
        entity.onboardingCompleted = user.onboardingCompleted();
        entity.passwordHash = user.passwordHash();
        entity.wechatOpenid = user.wechatOpenid();
        entity.wechatUnionid = user.wechatUnionid();
        entity.status = user.status();
        entity.lastLoginAt = user.lastLoginAt();
        entity.createdAt = user.createdAt();
        entity.updatedAt = user.updatedAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    IdentityUser toDomain() {
        return new IdentityUser(
                id,
                email,
                displayName,
                agentStyleName,
                agentStylePrompt,
                onboardingCompleted,
                passwordHash,
                wechatOpenid,
                wechatUnionid,
                status,
                lastLoginAt,
                createdAt,
                updatedAt
        );
    }

    void touchLastLogin() {
        lastLoginAt = Instant.now();
    }
}
