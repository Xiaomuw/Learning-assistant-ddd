package com.learningassistant.settings.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.ModelConfigUpdateRequest;
import com.learningassistant.settings.application.SettingsApplicationService;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

class SettingsControllerTest {
    private final SettingsApplicationService settingsApplicationService = mock(SettingsApplicationService.class);
    private final SettingsController controller = new SettingsController(settingsApplicationService);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicSettingsRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                SettingsController.class.getMethod("modelConfig", String.class),
                Contracts.PublicApiOperations.GET_MODEL_SETTINGS
        );
        assertRoute(
                SettingsController.class.getMethod(
                        "updateModelConfig",
                        String.class,
                        ModelConfigUpdateRequest.class
                ),
                Contracts.PublicApiOperations.UPDATE_MODEL_SETTINGS
        );
        assertRoute(
                SettingsController.class.getMethod("modelHealth", String.class, String.class),
                Contracts.PublicApiOperations.MODEL_HEALTH
        );
        assertRoute(
                SettingsController.class.getMethod("langSmithHealth", String.class),
                Contracts.PublicApiOperations.LANGSMITH_HEALTH
        );
    }

    @Test
    void modelConfigUsesGeneratedResponseContract() throws Exception {
        when(settingsApplicationService.modelConfig("u1")).thenReturn(new SettingsApplicationService.ModelConfigResult(
                "deepseek-v4-flash",
                "models/gemini-embedding-2",
                List.of(new SettingsApplicationService.ModelOption(
                        "deepseek-v4-flash",
                        "DeepSeek-V4-Flash",
                        "DeepSeek",
                        "V4"
                )),
                true,
                Contracts.ModelSwitchingStatuses.AVAILABLE,
                "deepseek-v4-pro"
        ));

        var response = controller.modelConfig("u1");
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertThat(response.currentModel()).isEqualTo("deepseek-v4-flash");
        assertThat(response.availableModels()).singleElement().satisfies(option -> {
            assertThat(option.id()).isEqualTo("deepseek-v4-flash");
            assertThat(option.label()).isEqualTo("DeepSeek-V4-Flash");
            assertThat(option.provider()).isEqualTo("DeepSeek");
            assertThat(option.family()).isEqualTo("V4");
        });
        assertThat(json.get("current_model").asText()).isEqualTo("deepseek-v4-flash");
        assertThat(json.get("embedding_model").asText()).isEqualTo("models/gemini-embedding-2");
        assertThat(json.get("model_switching_enabled").asBoolean()).isTrue();
        assertThat(json.get("locked_model").asText()).isEqualTo("deepseek-v4-pro");
    }

    @Test
    void updateModelConfigUsesGeneratedRequestContract() {
        when(settingsApplicationService.updateModelConfig("u1", "deepseek-v4-flash"))
                .thenReturn(new SettingsApplicationService.ModelConfigResult(
                        "deepseek-v4-flash",
                        "models/gemini-embedding-2",
                        List.of(),
                        true,
                        Contracts.ModelSwitchingStatuses.AVAILABLE,
                        "deepseek-v4-pro"
                ));

        var response = controller.updateModelConfig("u1", new ModelConfigUpdateRequest("deepseek-v4-flash"));

        assertThat(response.currentModel()).isEqualTo("deepseek-v4-flash");
        verify(settingsApplicationService).updateModelConfig("u1", "deepseek-v4-flash");
    }

    @Test
    void modelHealthUsesGeneratedResponseContract() throws Exception {
        when(settingsApplicationService.modelHealth("u1", "deepseek-v4-pro"))
                .thenReturn(new SettingsApplicationService.ModelHealthResult(
                        "deepseek-v4-pro",
                        true,
                        "",
                        false,
                        Contracts.ModelSwitchingStatuses.DEVELOPMENT,
                        true,
                        false
                ));

        var response = controller.modelHealth("u1", "deepseek-v4-pro");
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertThat(response.chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(response.chatModelOk()).isTrue();
        assertThat(response.supportsToolCalling()).isTrue();
        assertThat(response.supportsStructuredOutput()).isFalse();
        assertThat(json.get("chat_model").asText()).isEqualTo("deepseek-v4-pro");
        assertThat(json.get("chat_model_ok").asBoolean()).isTrue();
        assertThat(json.get("supports_tool_calling").asBoolean()).isTrue();
        assertThat(json.get("supports_structured_output").asBoolean()).isFalse();
    }

    @Test
    void langSmithHealthUsesGeneratedResponseContract() throws Exception {
        when(settingsApplicationService.langSmithHealth("u1"))
                .thenReturn(new SettingsApplicationService.LangSmithHealthResult(
                        Contracts.LangSmithHealthStatuses.SDK_UNAVAILABLE,
                        false,
                        "learning-assistant-java",
                        "https://api.smith.langchain.com",
                        true,
                        false,
                        false,
                        true,
                        "learning-assistant-java",
                        "https://api.smith.langchain.com",
                        null,
                        null
                ));

        var response = controller.langSmithHealth("u1");
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertThat(response.status()).isEqualTo(Contracts.LangSmithHealthStatuses.SDK_UNAVAILABLE);
        assertThat(response.hasApiKey()).isTrue();
        assertThat(response.clientReady()).isFalse();
        assertThat(json.get("status").asText()).isEqualTo(Contracts.LangSmithHealthStatuses.SDK_UNAVAILABLE);
        assertThat(json.get("project").asText()).isEqualTo("learning-assistant-java");
        assertThat(json.get("has_api_key").asBoolean()).isTrue();
        assertThat(json.toString()).doesNotContain("LANGSMITH_API_KEY");
        verify(settingsApplicationService).langSmithHealth("u1");
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(publicMethodPath(method, operation.method())).containsExactly(operation.path());
        assertThat(operation.pathParameters()).isEmpty();
        assertRequestParamNames(method, operation);
    }

    private String[] publicMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                SettingsController.class.getAnnotation(RequestMapping.class).value(),
                SettingsController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> stripApiPrefix(prefix + path))
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
            );
            case "PUT" -> mappingPath(
                    method.getAnnotation(PutMapping.class).value(),
                    method.getAnnotation(PutMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        return value.length == 0 ? path : value;
    }

    private String stripApiPrefix(String path) {
        if (path.equals("/api")) {
            return "/";
        }
        return path.startsWith("/api/") ? path.substring("/api".length()) : path;
    }

    private void assertRequestParamNames(Method method, Contracts.ApiOperation operation) {
        List<String> requestParamNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(RequestParam.class)))
                .map(this::requestParamName)
                .toList();

        assertThat(requestParamNames).containsExactlyInAnyOrderElementsOf(operation.queryParameters());
    }

    private String requestParamName(RequestParam annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }
}
