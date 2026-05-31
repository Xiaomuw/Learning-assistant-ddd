package com.learningassistant.gateway.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "learning.gateway")
public record GatewayRoutingProperties(
        String identityServiceUrl,
        String conversationServiceUrl,
        String knowledgeServiceUrl,
        String practiceServiceUrl,
        String masteryServiceUrl,
        String settingsServiceUrl
) {
    public String identityServiceUrl() {
        return normalize(identityServiceUrl, "http://localhost:8101");
    }

    public String conversationServiceUrl() {
        return normalize(conversationServiceUrl, "http://localhost:8103");
    }

    public String knowledgeServiceUrl() {
        return normalize(knowledgeServiceUrl, "http://localhost:8102");
    }

    public String practiceServiceUrl() {
        return normalize(practiceServiceUrl, "http://localhost:8104");
    }

    public String masteryServiceUrl() {
        return normalize(masteryServiceUrl, "http://localhost:8105");
    }

    public String settingsServiceUrl() {
        return normalize(settingsServiceUrl, "http://localhost:8106");
    }

    private String normalize(String value, String fallback) {
        String normalized = String.valueOf(value == null ? "" : value).trim();
        if (normalized.isBlank()) {
            return fallback;
        }
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }
}
