package com.learningassistant.settings.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts.ErrorResponse;
import com.learningassistant.settings.application.SettingsApplicationException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class ApiExceptionHandlerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void settingsErrorsUseGeneratedPublicErrorResponseContract() throws Exception {
        ResponseEntity<ErrorResponse> response = handler.application(
                SettingsApplicationException.validation("模型配置无效")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(toMap(response.getBody()))
                .containsEntry("code", "validation_error")
                .containsEntry("reason", "validation_error")
                .containsEntry("detail", "模型配置无效")
                .containsEntry("error", "模型配置无效");
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }
}
