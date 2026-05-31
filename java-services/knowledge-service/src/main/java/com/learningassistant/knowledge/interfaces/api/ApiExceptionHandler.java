package com.learningassistant.knowledge.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.knowledge.application.KnowledgeApplicationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(KnowledgeApplicationException.class)
    ResponseEntity<ErrorResponse> application(KnowledgeApplicationException exc) {
        return errorResponse(exc.status(), error(exc.code(), exc.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MissingRequestHeaderException.class})
    ResponseEntity<ErrorResponse> validation(Exception exc) {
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
