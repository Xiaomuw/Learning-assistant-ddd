package com.learningassistant.conversation.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

@Component
public class ChatJobIdFactory {
    public String create(String userId, String requestId, String clientRequestId) {
        return createScoped("chat-sync", userId, requestId, clientRequestId);
    }

    public String createScoped(String scope, String userId, String requestId, String clientRequestId) {
        if (clientRequestId != null && !clientRequestId.isBlank()) {
            return scope + "-" + sha256(userId + "\0" + clientRequestId).substring(0, 32);
        }
        return requestId;
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 digest is unavailable", exc);
        }
    }
}
