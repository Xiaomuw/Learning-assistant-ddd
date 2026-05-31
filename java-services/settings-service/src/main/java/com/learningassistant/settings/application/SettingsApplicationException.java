package com.learningassistant.settings.application;

import org.springframework.http.HttpStatus;

public class SettingsApplicationException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private SettingsApplicationException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static SettingsApplicationException unauthorized(String message) {
        return new SettingsApplicationException(HttpStatus.UNAUTHORIZED, "authentication_required", message);
    }

    public static SettingsApplicationException validation(String message) {
        return new SettingsApplicationException(HttpStatus.BAD_REQUEST, "validation_error", message);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
