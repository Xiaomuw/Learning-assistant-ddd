package com.learningassistant.conversation.interfaces.api;

import com.learningassistant.contracts.chat.ChatRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class AuthenticatedUserGuard {
    public String requireAuthenticatedUser(String authenticatedUserId) {
        String normalized = String.valueOf(authenticatedUserId == null ? "" : authenticatedUserId).trim();
        if (normalized.isBlank()) {
            throw new ChatAccessDeniedException(
                    HttpStatus.UNAUTHORIZED,
                    "authentication_required",
                    "请先登录"
            );
        }
        return normalized;
    }

    public String requireMatchingUser(String authenticatedUserId, ChatRequest request) {
        return requireMatchingUserId(authenticatedUserId, request.userId());
    }

    public String requireMatchingUserId(String authenticatedUserId, String userId) {
        String normalized = requireAuthenticatedUser(authenticatedUserId);
        if (!normalized.equals(userId)) {
            throw new ChatAccessDeniedException(
                    HttpStatus.FORBIDDEN,
                    "user_mismatch",
                    "请求用户与登录用户不一致"
            );
        }
        return normalized;
    }
}
