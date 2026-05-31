package com.learningassistant.knowledge.interfaces.api;

import com.learningassistant.knowledge.application.KnowledgeApplicationException;

public class KnowledgeAuthGuard {
    public String requireAuthenticatedUser(String authenticatedUserId) {
        String normalized = String.valueOf(authenticatedUserId == null ? "" : authenticatedUserId).trim();
        if (normalized.isBlank()) {
            throw KnowledgeApplicationException.unauthorized("请先登录");
        }
        return normalized;
    }
}
