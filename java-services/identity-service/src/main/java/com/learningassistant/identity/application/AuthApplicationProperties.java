package com.learningassistant.identity.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "learning.auth")
public record AuthApplicationProperties(
        String jwtSecret,
        int accessTokenMinutes,
        int refreshTokenDays,
        int registerCodeTtlSeconds,
        int registerCodeCooldownSeconds,
        boolean cookieSecure,
        String devRegisterCode
) {
    public String jwtSecret() {
        return jwtSecret == null || jwtSecret.isBlank() ? "dev-secret-change-me" : jwtSecret;
    }

    public int accessTokenMinutes() {
        return accessTokenMinutes <= 0 ? 15 : accessTokenMinutes;
    }

    public int refreshTokenDays() {
        return refreshTokenDays <= 0 ? 7 : refreshTokenDays;
    }

    public int registerCodeTtlSeconds() {
        return registerCodeTtlSeconds <= 0 ? 600 : registerCodeTtlSeconds;
    }

    public int registerCodeCooldownSeconds() {
        return registerCodeCooldownSeconds <= 0 ? 60 : registerCodeCooldownSeconds;
    }

    public String devRegisterCode() {
        return devRegisterCode == null || devRegisterCode.isBlank() ? "123456" : devRegisterCode;
    }
}
