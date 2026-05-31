package com.learningassistant.identity.domain;

import java.time.Instant;

public record IdentityUser(
        String id,
        String email,
        String displayName,
        String agentStyleName,
        String agentStylePrompt,
        boolean onboardingCompleted,
        String passwordHash,
        String wechatOpenid,
        String wechatUnionid,
        String status,
        Instant lastLoginAt,
        Instant createdAt,
        Instant updatedAt
) {
    public boolean active() {
        return "active".equals(status);
    }
}
