package com.learningassistant.conversation.application;

import java.util.concurrent.TimeUnit;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "learning.chat")
public record ChatApplicationProperties(
        int inlineBudgetSeconds,
        int pollRetryAfterMs,
        int jobTtlSeconds,
        int aiTaskDeadlineSeconds
) {
    public int inlineBudgetSeconds() {
        return Math.max(0, Math.min(inlineBudgetSeconds, 30));
    }

    public int pollRetryAfterMs() {
        return pollRetryAfterMs <= 0 ? 2000 : pollRetryAfterMs;
    }

    public int jobTtlSeconds() {
        return jobTtlSeconds <= 0 ? 3600 : jobTtlSeconds;
    }

    public long aiTaskDeadlineMs() {
        int ttlSeconds = jobTtlSeconds();
        int configuredSeconds = aiTaskDeadlineSeconds <= 0 ? Math.min(ttlSeconds, 120) : aiTaskDeadlineSeconds;
        int boundedSeconds = Math.max(1, Math.min(configuredSeconds, ttlSeconds));
        return TimeUnit.SECONDS.toMillis(boundedSeconds);
    }
}
