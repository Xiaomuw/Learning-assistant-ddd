package com.learningassistant.conversation.interfaces.api;

import org.springframework.http.HttpStatus;

public class ChatAccessDeniedException extends RuntimeException {
    private final HttpStatus status;
    private final String reason;

    public ChatAccessDeniedException(HttpStatus status, String reason, String message) {
        super(message);
        this.status = status;
        this.reason = reason;
    }

    public HttpStatus status() {
        return status;
    }

    public String reason() {
        return reason;
    }
}
