package com.learningassistant.knowledge.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.knowledge.application.KnowledgeApplicationException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class ApiExceptionHandlerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void knowledgeErrorsUseGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.application(
                KnowledgeApplicationException.notFound("笔记本不存在")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "not_found")
                .containsEntry("reason", "not_found")
                .containsEntry("detail", "笔记本不存在")
                .containsEntry("error", "笔记本不存在");
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }
}
