package com.learningassistant.mastery.application;

import org.springframework.http.HttpStatus;

public class MasteryApplicationException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private MasteryApplicationException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static MasteryApplicationException unauthorized(String message) {
        return new MasteryApplicationException(HttpStatus.UNAUTHORIZED, "authentication_required", message);
    }

    public static MasteryApplicationException forbidden(String message) {
        return new MasteryApplicationException(HttpStatus.FORBIDDEN, "forbidden", message);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
