package com.learningassistant.identity.application;

import org.springframework.http.HttpStatus;

public class IdentityApplicationException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public IdentityApplicationException(HttpStatus status, String code, String message) {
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

    public static IdentityApplicationException unauthorized(String message) {
        return new IdentityApplicationException(HttpStatus.UNAUTHORIZED, "unauthorized", message);
    }

    public static IdentityApplicationException forbidden(String message) {
        return new IdentityApplicationException(HttpStatus.FORBIDDEN, "forbidden", message);
    }

    public static IdentityApplicationException conflict(String message) {
        return new IdentityApplicationException(HttpStatus.CONFLICT, "conflict", message);
    }

    public static IdentityApplicationException validation(String message) {
        return new IdentityApplicationException(HttpStatus.BAD_REQUEST, "validation_error", message);
    }
}
