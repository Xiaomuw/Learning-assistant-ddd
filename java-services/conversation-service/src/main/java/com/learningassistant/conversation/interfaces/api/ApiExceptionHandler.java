package com.learningassistant.conversation.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.conversation.application.ChatJobNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(ChatAccessDeniedException.class)
    ResponseEntity<ErrorResponse> accessDenied(ChatAccessDeniedException exc) {
        return errorResponse(exc.status(), error(exc.reason(), exc.getMessage()));
    }

    @ExceptionHandler(ChatJobNotFoundException.class)
    ResponseEntity<ErrorResponse> notFound(ChatJobNotFoundException exc) {
        return errorResponse(HttpStatus.NOT_FOUND, error("chat_job_not_found", "聊天任务不存在"));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> validation(MethodArgumentNotValidException exc) {
        return errorResponse(HttpStatus.BAD_REQUEST, error("validation_error", "请求参数不合法"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorResponse> illegalArgument(IllegalArgumentException exc) {
        return errorResponse(HttpStatus.BAD_REQUEST, error("validation_error", exc.getMessage()));
    }

    private ResponseEntity<ErrorResponse> errorResponse(HttpStatus status, ErrorResponse body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private ErrorResponse error(String reason, String detail) {
        String normalizedReason = reason == null || reason.isBlank() ? "unknown_error" : reason;
        String normalizedDetail = detail == null || detail.isBlank() ? normalizedReason : detail;
        return new ErrorResponse(normalizedReason, normalizedDetail, normalizedDetail, normalizedReason);
    }
}
