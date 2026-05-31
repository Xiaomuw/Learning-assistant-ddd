package com.learningassistant.conversation.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.conversation.application.ChatJobNotFoundException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class ApiExceptionHandlerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void chatErrorsUseGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.accessDenied(new ChatAccessDeniedException(
                HttpStatus.UNAUTHORIZED,
                "authentication_required",
                "需要登录后访问"
        ));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "authentication_required")
                .containsEntry("reason", "authentication_required")
                .containsEntry("detail", "需要登录后访问")
                .containsEntry("error", "需要登录后访问");
    }

    @Test
    void chatJobNotFoundUsesGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.notFound(new ChatJobNotFoundException("job-1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "chat_job_not_found")
                .containsEntry("reason", "chat_job_not_found")
                .containsEntry("detail", "聊天任务不存在")
                .containsEntry("error", "聊天任务不存在");
    }

    @Test
    void illegalArgumentUsesGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.illegalArgument(
                new IllegalArgumentException("unsupported source_policy: notebook-only")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "validation_error")
                .containsEntry("reason", "validation_error")
                .containsEntry("detail", "unsupported source_policy: notebook-only")
                .containsEntry("error", "unsupported source_policy: notebook-only");
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }
}
