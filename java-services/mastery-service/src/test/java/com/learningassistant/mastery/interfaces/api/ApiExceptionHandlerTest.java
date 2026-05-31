package com.learningassistant.mastery.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.mastery.application.MasteryApplicationException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class ApiExceptionHandlerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void masteryErrorsUseGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.application(
                MasteryApplicationException.unauthorized("需要登录后访问")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "authentication_required")
                .containsEntry("reason", "authentication_required")
                .containsEntry("detail", "需要登录后访问")
                .containsEntry("error", "需要登录后访问");
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }
}
