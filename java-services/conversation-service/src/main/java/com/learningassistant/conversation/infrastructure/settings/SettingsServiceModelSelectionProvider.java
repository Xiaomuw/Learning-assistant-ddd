package com.learningassistant.conversation.infrastructure.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.ModelConfigResponse;
import com.learningassistant.conversation.application.ModelSelection;
import com.learningassistant.conversation.application.ModelSelectionProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SettingsServiceModelSelectionProvider implements ModelSelectionProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(SettingsServiceModelSelectionProvider.class);
    private static final Set<String> CONTRACT_MODEL_SWITCHING_STATUSES = Set.of(
            Contracts.ModelSwitchingStatuses.AVAILABLE,
            Contracts.ModelSwitchingStatuses.DEVELOPMENT
    );

    private final String settingsServiceUrl;
    private final long timeoutMs;
    private final String fallbackChatModel;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public SettingsServiceModelSelectionProvider(
            @Value("${learning.settings.service-url:http://localhost:8106}") String settingsServiceUrl,
            @Value("${learning.settings.model-selection-timeout-ms:800}") long timeoutMs,
            @Value("${learning.settings.fallback-chat-model:deepseek-v4-pro}") String fallbackChatModel,
            ObjectMapper objectMapper
    ) {
        this.settingsServiceUrl = trimTrailingSlash(settingsServiceUrl);
        this.timeoutMs = Math.max(200, timeoutMs);
        this.fallbackChatModel = normalize(fallbackChatModel).isBlank() ? "deepseek-v4-pro" : normalize(fallbackChatModel);
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .build();
    }

    @Override
    public ModelSelection selectForUser(String userId) {
        try {
            Contracts.ApiOperation operation = Contracts.PublicApiOperations.GET_MODEL_SETTINGS;
            Contracts.ApiRequest apiRequest = Contracts.buildPublicApiRequest(operation);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(settingsServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("X-Authenticated-User-ID", normalize(userId))
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                LOGGER.warn("settings-service model selection returned status {}, falling back to {}", response.statusCode(), fallbackChatModel);
                return fallback("settings_status_" + response.statusCode());
            }
            ModelConfigResponse body = objectMapper.readValue(response.body(), ModelConfigResponse.class);
            String chatModel = normalize(body.currentModel());
            if (chatModel.isBlank()) {
                return fallback("settings_missing_current_model");
            }
            String modelSwitchingStatus = normalize(body.modelSwitchingStatus());
            if (!CONTRACT_MODEL_SWITCHING_STATUSES.contains(modelSwitchingStatus)) {
                LOGGER.warn("settings-service model selection returned non-contract model_switching_status {}, falling back to {}", modelSwitchingStatus, fallbackChatModel);
                return fallback("settings_invalid_model_switching_status");
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("model_switching_enabled", Boolean.TRUE.equals(body.modelSwitchingEnabled()));
            metadata.put("model_switching_status", modelSwitchingStatus);
            metadata.put("locked_model", normalize(body.lockedModel()));
            return new ModelSelection(chatModel, "settings-service", metadata);
        } catch (Exception exc) {
            LOGGER.warn("settings-service model selection failed, falling back to {}", fallbackChatModel, exc);
            return fallback("settings_unavailable");
        }
    }

    private ModelSelection fallback(String reason) {
        return new ModelSelection(fallbackChatModel, "conversation-fallback", Map.of("reason", reason));
    }

    private String trimTrailingSlash(String url) {
        String normalized = normalize(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8106" : normalized;
    }

    private String normalize(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
