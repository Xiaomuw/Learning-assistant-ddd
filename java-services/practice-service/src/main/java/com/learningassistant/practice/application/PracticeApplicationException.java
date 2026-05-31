package com.learningassistant.practice.application;

import org.springframework.http.HttpStatus;

public class PracticeApplicationException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public PracticeApplicationException(HttpStatus status, String code, String message) {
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

    public static PracticeApplicationException unauthorized(String message) {
        return new PracticeApplicationException(HttpStatus.UNAUTHORIZED, "authentication_required", message);
    }

    public static PracticeApplicationException forbidden(String message) {
        return new PracticeApplicationException(HttpStatus.FORBIDDEN, "forbidden", message);
    }

    public static PracticeApplicationException validation(String message) {
        return new PracticeApplicationException(HttpStatus.BAD_REQUEST, "validation_error", message);
    }
}
