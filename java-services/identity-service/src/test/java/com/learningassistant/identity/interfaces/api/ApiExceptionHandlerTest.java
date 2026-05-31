package com.learningassistant.identity.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.identity.application.IdentityApplicationException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class ApiExceptionHandlerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void identityErrorsUseGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.handleIdentityException(
                IdentityApplicationException.unauthorized("登录已失效")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "unauthorized")
                .containsEntry("reason", "unauthorized")
                .containsEntry("detail", "登录已失效")
                .containsEntry("error", "登录已失效");
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }
}
