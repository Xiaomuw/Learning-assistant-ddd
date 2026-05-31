package com.learningassistant.identity.application;

public record RegisterCodeDispatch(
        String message,
        int expiresInSeconds,
        int resendAfterSeconds
) {
}
