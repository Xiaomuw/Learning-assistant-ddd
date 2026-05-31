package com.learningassistant.identity.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.identity.application.IdentityApplicationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(IdentityApplicationException.class)
    public ResponseEntity<ErrorResponse> handleIdentityException(IdentityApplicationException exc) {
        return errorResponse(exc.status(), error(exc.code(), exc.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException exc) {
        return errorResponse(HttpStatus.BAD_REQUEST, error("validation_error", "请求参数不合法"));
    }

    private ResponseEntity<ErrorResponse> errorResponse(HttpStatus status, ErrorResponse body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private ErrorResponse error(String reason, String detail) {
        String safeReason = reason == null || reason.isBlank() ? "internal_error" : reason;
        String safeDetail = detail == null || detail.isBlank() ? safeReason : detail;
        return new ErrorResponse(safeReason, safeDetail, safeDetail, safeReason);
    }
}
