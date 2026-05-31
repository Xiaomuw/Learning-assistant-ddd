package com.learningassistant.settings.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.settings.domain.AppSetting;
import com.learningassistant.settings.domain.AppSettingRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SettingsApplicationServiceTest {
    private InMemoryAppSettingRepository settingRepository;
    private FakeSettingsEnvironment environment;
    private SettingsApplicationService service;

    @BeforeEach
    void setUp() {
        settingRepository = new InMemoryAppSettingRepository();
        environment = new FakeSettingsEnvironment();
        service = new SettingsApplicationService(settingRepository, environment);
    }

    @Test
    void lockedModeReturnsSingleModelAndAcceptsSameModelUpdate() {
        environment.put("LOCKED_CHAT_MODEL", "deepseek-v4-pro");

        var config = service.modelConfig("u1");
        var updated = service.updateModelConfig("u1", "deepseek-v4-pro");

        assertThat(config.currentModel()).isEqualTo("deepseek-v4-pro");
        assertThat(config.modelSwitchingEnabled()).isFalse();
        assertThat(config.availableModels()).hasSize(1);
        assertThat(updated.lockedModel()).isEqualTo("deepseek-v4-pro");
        assertThat(settingRepository.values).containsEntry("chat_model", "deepseek-v4-pro");
    }

    @Test
    void lockedModeRejectsDifferentModel() {
        environment.put("LOCKED_CHAT_MODEL", "deepseek-v4-pro");

        assertThatThrownBy(() -> service.updateModelConfig("u1", "deepseek-v4-flash"))
                .isInstanceOf(SettingsApplicationException.class)
                .hasMessageContaining("当前部署未启用模型切换")
                .hasMessageContaining("当前仅支持")
                .hasMessageNotContaining("待开发");
    }

    @Test
    void switchingModePersistsAllowedModelWhenCredentialExists() {
        environment.put("MODEL_SWITCHING_ENABLED", "true");
        environment.put("LOCKED_CHAT_MODEL", "deepseek-v4-pro");
        environment.put("FALLBACK_CHAT_MODEL", "deepseek-v4-flash");
        environment.put("SELECTABLE_CHAT_MODELS", "openai-gpt-4.1,z-ai/glm4.7");
        environment.put("DEEPSEEK_API_KEY", "test-key");

        var updated = service.updateModelConfig("u1", "deepseek-v4-flash");

        assertThat(updated.modelSwitchingEnabled()).isTrue();
        assertThat(updated.currentModel()).isEqualTo("deepseek-v4-flash");
        assertThat(updated.availableModels()).extracting(SettingsApplicationService.ModelOption::id)
                .contains("deepseek-v4-pro", "deepseek-v4-flash", "openai-gpt-4.1", "z-ai/glm4.7");
        assertThat(settingRepository.values).containsEntry("chat_model", "deepseek-v4-flash");
    }

    @Test
    void switchingModeRejectsUnavailableModel() {
        environment.put("MODEL_SWITCHING_ENABLED", "true");
        environment.put("LOCKED_CHAT_MODEL", "deepseek-v4-pro");
        environment.put("DEEPSEEK_API_KEY", "test-key");

        assertThatThrownBy(() -> service.updateModelConfig("u1", "unknown-model"))
                .isInstanceOf(SettingsApplicationException.class)
                .hasMessageContaining("不可选");
    }

    @Test
    void healthReportsCredentialAndProfileCapabilities() {
        environment.put("LOCKED_CHAT_MODEL", "deepseek-v4-pro");

        var missing = service.modelHealth("u1", null);
        environment.put("DEEPSEEK_API_KEY", "test-key");
        var ok = service.modelHealth("u1", null);

        assertThat(missing.chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(missing.chatModelOk()).isFalse();
        assertThat(missing.chatModelError()).contains("DEEPSEEK_API_KEY");
        assertThat(ok.chatModelOk()).isTrue();
        assertThat(ok.supportsToolCalling()).isTrue();
        assertThat(ok.supportsStructuredOutput()).isFalse();
    }

    @Test
    void localEmbeddingProviderReportsDeterministicEmbeddingModel() {
        environment.put("EMBEDDING_PROVIDER", "local");

        var defaultConfig = service.modelConfig("u1");
        environment.put("LOCAL_EMBEDDING_MODEL", "local-smoke-embedding");
        var customConfig = service.modelConfig("u1");

        assertThat(defaultConfig.embeddingModel()).isEqualTo("local-deterministic-embedding");
        assertThat(customConfig.embeddingModel()).isEqualTo("local-smoke-embedding");
    }

    @Test
    void langSmithHealthReportsRedactedEnvironmentReadiness() {
        environment.put("LANGSMITH_TRACING", "true");
        environment.put("LANGSMITH_API_KEY", "test-secret-key");
        environment.put("LANGSMITH_PROJECT", "learning-assistant-java");
        environment.put("LANGSMITH_ENDPOINT", "https://api.smith.langchain.com");
        environment.put("LANGCHAIN_TRACING_V2", "true");
        environment.put("LANGCHAIN_PROJECT", "learning-assistant-java");
        environment.put("LANGCHAIN_ENDPOINT", "https://api.smith.langchain.com");

        var health = service.langSmithHealth("u1");

        assertThat(health.status()).isEqualTo(Contracts.LangSmithHealthStatuses.SDK_UNAVAILABLE);
        assertThat(health.enabled()).isFalse();
        assertThat(health.project()).isEqualTo("learning-assistant-java");
        assertThat(health.endpoint()).isEqualTo("https://api.smith.langchain.com");
        assertThat(health.hasApiKey()).isTrue();
        assertThat(health.sdkAvailable()).isFalse();
        assertThat(health.clientReady()).isFalse();
        assertThat(health.langChainTracingV2()).isTrue();
        assertThat(health.langChainProject()).isEqualTo("learning-assistant-java");
        assertThat(health.langChainEndpoint()).isEqualTo("https://api.smith.langchain.com");
        assertThat(health.toString()).doesNotContain("test-secret-key");
    }

    @Test
    void langSmithHealthReportsDisabledWithoutTracing() {
        var health = service.langSmithHealth("u1");

        assertThat(health.status()).isEqualTo(Contracts.LangSmithHealthStatuses.DISABLED);
        assertThat(health.enabled()).isFalse();
        assertThat(health.hasApiKey()).isFalse();
        assertThat(health.project()).isEqualTo("learning-assistant");
        assertThat(health.endpoint()).isEqualTo("https://api.smith.langchain.com");
    }

    @Test
    void rejectsMissingAuthenticatedUser() {
        assertThatThrownBy(() -> service.modelConfig(""))
                .isInstanceOf(SettingsApplicationException.class)
                .hasMessageContaining("需要登录");
    }

    private static final class InMemoryAppSettingRepository implements AppSettingRepository {
        private final Map<String, String> values = new LinkedHashMap<>();

        @Override
        public Optional<AppSetting> findByKey(String key) {
            return Optional.ofNullable(values.get(key)).map(value -> new AppSetting(key, value, Instant.now()));
        }

        @Override
        public AppSetting save(String key, String value) {
            values.put(key, value);
            return new AppSetting(key, value, Instant.now());
        }
    }

    private static final class FakeSettingsEnvironment implements SettingsEnvironment {
        private final Map<String, String> values = new LinkedHashMap<>();

        @Override
        public String getenv(String name) {
            return values.get(name);
        }

        void put(String name, String value) {
            values.put(name, value);
        }
    }
}
