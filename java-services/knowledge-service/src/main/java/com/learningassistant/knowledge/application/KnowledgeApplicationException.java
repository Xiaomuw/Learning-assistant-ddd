package com.learningassistant.knowledge.application;

import org.springframework.http.HttpStatus;

public class KnowledgeApplicationException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public KnowledgeApplicationException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static KnowledgeApplicationException notFound(String message) {
        return new KnowledgeApplicationException(HttpStatus.NOT_FOUND, "not_found", message);
    }

    public static KnowledgeApplicationException forbidden(String message) {
        return new KnowledgeApplicationException(HttpStatus.FORBIDDEN, "forbidden", message);
    }

    public static KnowledgeApplicationException unauthorized(String message) {
        return new KnowledgeApplicationException(HttpStatus.UNAUTHORIZED, "authentication_required", message);
    }

    public static KnowledgeApplicationException validation(String message) {
        return new KnowledgeApplicationException(HttpStatus.BAD_REQUEST, "validation_error", message);
    }
}
