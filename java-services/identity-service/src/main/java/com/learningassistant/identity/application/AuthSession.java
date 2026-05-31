package com.learningassistant.identity.application;

public record AuthSession(
        AuthUserView user,
        String accessToken,
        String refreshToken,
        int expiresInSeconds
) {
}
