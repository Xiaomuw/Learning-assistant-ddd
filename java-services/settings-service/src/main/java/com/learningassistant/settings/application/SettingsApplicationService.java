package com.learningassistant.settings.application;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.settings.domain.AppSettingRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SettingsApplicationService {
    static final String DEFAULT_CHAT_MODEL = "deepseek-v4-pro";
    static final String DEFAULT_FALLBACK_CHAT_MODEL = "deepseek-v4-flash";
    static final String DEFAULT_GOOGLE_EMBEDDING_MODEL = "models/gemini-embedding-2";
    static final String DEFAULT_OPENAI_EMBEDDING_MODEL = "text-embedding-3-small";
    static final String DEFAULT_LOCAL_EMBEDDING_MODEL = "local-deterministic-embedding";

    private static final String CHAT_MODEL_SETTING = "chat_model";
    private static final List<String> PREFERRED_MODEL_ORDER = List.of(
            "deepseek-v4-pro",
            "deepseek-v4-flash",
            "openai-gpt-4.1",
            "anthropic-claude-3-haiku-20240306",
            "openai-gpt-5",
            "z-ai/glm4.7",
            "openai-gpt-oss-20b",
            "openai-gpt-oss-120b",
            "openai-gpt-4o",
            "openai-gpt-4o-mini",
            "openai-gpt-5-mini",
            "openai-gpt-5.4-mini",
            "openai-gpt-5.4",
            "google-gemini-2.5-pro",
            "google-gemini-2.5-flash",
            "alibaba-qwen3-32b",
            "glm-5",
            "kimi-k2.5",
            "llama3.3-70b-instruct",
            "deepseek-r1-distill-llama-70b"
    );
    private static final List<ModelRule> MODEL_RULES = List.of(
            new ModelRule("openai-gpt-", "OpenAI", "GPT"),
            new ModelRule("openai-o", "OpenAI", "Reasoning"),
            new ModelRule("anthropic-claude-", "Anthropic", "Claude"),
            new ModelRule("z-ai/glm", "NVIDIA", "GLM"),
            new ModelRule("google-gemini", "Google", "Gemini"),
            new ModelRule("gemini", "Google", "Gemini"),
            new ModelRule("alibaba-qwen", "Alibaba", "Qwen"),
            new ModelRule("qwen", "Alibaba", "Qwen"),
            new ModelRule("deepseek-v4", "DeepSeek", "V4"),
            new ModelRule("deepseek", "DeepSeek", "DeepSeek"),
            new ModelRule("glm", "Zhipu", "GLM"),
            new ModelRule("kimi", "Moonshot", "Kimi"),
            new ModelRule("llama", "Meta", "Llama"),
            new ModelRule("minimax", "MiniMax", "MiniMax"),
            new ModelRule("nvidia", "NVIDIA", "Nemotron"),
            new ModelRule("arcee", "Arcee", "Arcee")
    );

    private final AppSettingRepository settingRepository;
    private final SettingsEnvironment environment;

    public SettingsApplicationService(AppSettingRepository settingRepository, SettingsEnvironment environment) {
        this.settingRepository = settingRepository;
        this.environment = environment;
    }

    @Transactional(readOnly = true)
    public ModelConfigResult modelConfig(String authenticatedUserId) {
        requireAuthenticated(authenticatedUserId);
        return buildConfig(false);
    }

    @Transactional
    public ModelConfigResult updateModelConfig(String authenticatedUserId, String chatModel) {
        requireAuthenticated(authenticatedUserId);
        String requestedModel = normalize(chatModel);
        if (requestedModel.isBlank()) {
            throw SettingsApplicationException.validation("chat_model 不能为空");
        }

        String lockedModel = lockedChatModel();
        if (!modelSwitchingEnabled()) {
            if (!requestedModel.equals(lockedModel)) {
                throw SettingsApplicationException.validation("当前部署未启用模型切换，当前仅支持 " + optionLabel(lockedModel));
            }
            settingRepository.save(CHAT_MODEL_SETTING, lockedModel);
            return lockedConfig();
        }

        if (availableModels().stream().noneMatch(option -> option.id().equals(requestedModel))) {
            throw SettingsApplicationException.validation("该模型当前不可选，系统只展示当前账号真实可用的聊天模型");
        }
        ModelHealthResult health = modelHealth(authenticatedUserId, requestedModel);
        if (!health.chatModelOk()) {
            throw SettingsApplicationException.validation("该模型当前账号不可用或响应不稳定：" + health.chatModelError());
        }
        settingRepository.save(CHAT_MODEL_SETTING, requestedModel);
        return buildConfig(true);
    }

    @Transactional(readOnly = true)
    public ModelHealthResult modelHealth(String authenticatedUserId, String chatModel) {
        requireAuthenticated(authenticatedUserId);
        String selectedModel = modelSwitchingEnabled() && !normalize(chatModel).isBlank()
                ? normalize(chatModel)
                : activeChatModel();
        ModelProfile profile = modelProfile(selectedModel);
        String missingKey = missingCredentialReason(selectedModel);
        return new ModelHealthResult(
                selectedModel,
                missingKey == null,
                missingKey,
                modelSwitchingEnabled(),
                modelSwitchingStatus(),
                profile.supportsToolCalling(),
                profile.supportsStructuredOutput()
        );
    }

    @Transactional(readOnly = true)
    public LangSmithHealthResult langSmithHealth(String authenticatedUserId) {
        requireAuthenticated(authenticatedUserId);
        String project = envOrDefault("LANGSMITH_PROJECT", "learning-assistant");
        String endpoint = envOrDefault("LANGSMITH_ENDPOINT", "https://api.smith.langchain.com");
        boolean tracingRequested = boolEnv("LANGSMITH_TRACING", false);
        boolean hasApiKey = !blank(env("LANGSMITH_API_KEY"));
        boolean langChainTracingV2 = "true".equalsIgnoreCase(env("LANGCHAIN_TRACING_V2"));
        String langChainProject = env("LANGCHAIN_PROJECT");
        String langChainEndpoint = env("LANGCHAIN_ENDPOINT");

        if (!tracingRequested) {
            return new LangSmithHealthResult(
                    Contracts.LangSmithHealthStatuses.DISABLED,
                    false,
                    project,
                    endpoint,
                    hasApiKey,
                    false,
                    false,
                    langChainTracingV2,
                    langChainProject,
                    langChainEndpoint,
                    null,
                    null
            );
        }
        if (!hasApiKey) {
            return new LangSmithHealthResult(
                    Contracts.LangSmithHealthStatuses.MISSING_API_KEY,
                    false,
                    project,
                    endpoint,
                    false,
                    false,
                    false,
                    langChainTracingV2,
                    langChainProject,
                    langChainEndpoint,
                    null,
                    null
            );
        }
        return new LangSmithHealthResult(
                Contracts.LangSmithHealthStatuses.SDK_UNAVAILABLE,
                false,
                project,
                endpoint,
                true,
                false,
                false,
                langChainTracingV2,
                langChainProject,
                langChainEndpoint,
                null,
                null
        );
    }

    private ModelConfigResult buildConfig(boolean forceIncludeStored) {
        if (!modelSwitchingEnabled()) {
            return lockedConfig();
        }
        String currentModel = activeChatModel();
        List<ModelOption> availableModels = new ArrayList<>(availableModels());
        if (forceIncludeStored && availableModels.stream().noneMatch(option -> option.id().equals(currentModel))) {
            availableModels.add(modelOption(currentModel));
        }
        return new ModelConfigResult(
                currentModel,
                embeddingModel(),
                sortModelOptions(availableModels),
                true,
                modelSwitchingStatus(),
                lockedChatModel()
        );
    }

    private ModelConfigResult lockedConfig() {
        String lockedModel = lockedChatModel();
        return new ModelConfigResult(
                lockedModel,
                embeddingModel(),
                List.of(modelOption(lockedModel)),
                false,
                modelSwitchingStatus(),
                lockedModel
        );
    }

    private String activeChatModel() {
        if (!modelSwitchingEnabled()) {
            return lockedChatModel();
        }
        String configured = settingRepository.findByKey(CHAT_MODEL_SETTING)
                .map(setting -> normalize(setting.value()))
                .orElse(lockedChatModel());
        return availableModels().stream().anyMatch(option -> option.id().equals(configured))
                ? configured
                : lockedChatModel();
    }

    private List<ModelOption> availableModels() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        ids.add(lockedChatModel());
        ids.add(fallbackChatModel());
        for (String item : csv("SELECTABLE_CHAT_MODELS")) {
            ids.add(item);
        }
        return sortModelOptions(ids.stream()
                .map(this::normalize)
                .filter(model -> !model.isBlank())
                .filter(this::selectableChatModel)
                .map(this::modelOption)
                .toList());
    }

    private List<ModelOption> sortModelOptions(List<ModelOption> options) {
        Map<String, Integer> order = new LinkedHashMap<>();
        for (int index = 0; index < PREFERRED_MODEL_ORDER.size(); index++) {
            order.put(PREFERRED_MODEL_ORDER.get(index), index);
        }
        return options.stream()
                .distinct()
                .sorted((left, right) -> {
                    int leftOrder = order.getOrDefault(left.id(), PREFERRED_MODEL_ORDER.size() + 1);
                    int rightOrder = order.getOrDefault(right.id(), PREFERRED_MODEL_ORDER.size() + 1);
                    if (leftOrder != rightOrder) {
                        return Integer.compare(leftOrder, rightOrder);
                    }
                    int provider = left.provider().compareTo(right.provider());
                    return provider != 0 ? provider : left.label().compareTo(right.label());
                })
                .toList();
    }

    private ModelOption modelOption(String modelId) {
        String normalized = normalize(modelId);
        ModelIdentity identity = identity(normalized);
        return new ModelOption(normalized, optionLabel(normalized, identity.family()), identity.provider(), identity.family());
    }

    private String optionLabel(String modelId) {
        return optionLabel(modelId, identity(modelId).family());
    }

    private String optionLabel(String modelId, String family) {
        if ("GPT".equals(family)) {
            return modelId.replace("openai-", "").replace("gpt-", "GPT-").replace("oss", "OSS");
        }
        if ("Claude".equals(family)) {
            if ("anthropic-claude-3-haiku-20240306".equals(modelId)) {
                return "Claude 3 Haiku";
            }
            return modelId.replace("anthropic-", "").replace("claude-", "Claude ");
        }
        if ("Gemini".equals(family)) {
            return modelId.replace("google-", "").replace("gemini-", "Gemini-");
        }
        if ("Qwen".equals(family)) {
            return modelId.replace("alibaba-", "").replace("qwen", "Qwen");
        }
        if ("GLM".equals(family)) {
            if ("z-ai/glm4.7".equals(modelId.toLowerCase(Locale.ROOT))) {
                return "GLM-4.7";
            }
            return modelId.toUpperCase(Locale.ROOT);
        }
        if ("Kimi".equals(family)) {
            return modelId.replace("kimi-", "Kimi-");
        }
        if ("Llama".equals(family)) {
            return modelId.replace("llama", "Llama ");
        }
        if ("V4".equals(family)) {
            if ("deepseek-v4-pro".equals(modelId)) {
                return "DeepSeek-V4-Pro";
            }
            if ("deepseek-v4-flash".equals(modelId)) {
                return "DeepSeek-V4-Flash";
            }
            return modelId.replace("deepseek-v4-", "DeepSeek-V4-");
        }
        if ("DeepSeek".equals(family)) {
            return modelId.replace("deepseek-", "DeepSeek-");
        }
        return modelId;
    }

    private ModelProfile modelProfile(String modelId) {
        String normalized = normalize(modelId);
        return switch (normalized) {
            case "openai-gpt-4.1" -> new ModelProfile(true, true);
            case "anthropic-claude-3-haiku-20240306" -> new ModelProfile(false, false);
            case "openai-gpt-oss-20b", "openai-gpt-oss-120b", "openai-gpt-4o", "openai-gpt-4o-mini" ->
                    new ModelProfile(true, true);
            case "google-gemini-2.5-pro", "google-gemini-2.5-flash" -> new ModelProfile(true, true);
            case "z-ai/glm4.7" -> new ModelProfile(true, true);
            case "deepseek-v4-pro", "deepseek-v4-flash" -> new ModelProfile(true, false);
            default -> profileForFamily(identity(normalized).family());
        };
    }

    private ModelProfile profileForFamily(String family) {
        return switch (family) {
            case "GPT", "Reasoning", "Gemini", "Qwen", "GLM", "Kimi", "V4" -> new ModelProfile(true, true);
            default -> new ModelProfile(false, false);
        };
    }

    private String missingCredentialReason(String modelId) {
        String normalized = normalize(modelId).toLowerCase(Locale.ROOT);
        if (normalized.equals(nvidiaGlmModel().toLowerCase(Locale.ROOT)) || normalized.startsWith("z-ai/glm")) {
            return blank(env("NVIDIA_API_KEY")) ? "NVIDIA_API_KEY 未配置" : null;
        }
        if (normalized.startsWith("deepseek-")) {
            return blank(firstEnv("DEEPSEEK_API_KEY", "MODEL_ACCESS_KEY", "OPENAI_API_KEY"))
                    ? "DEEPSEEK_API_KEY 或 MODEL_ACCESS_KEY 未配置"
                    : null;
        }
        return blank(firstEnv("MODEL_ACCESS_KEY", "OPENAI_API_KEY"))
                ? "MODEL_ACCESS_KEY 或 OPENAI_API_KEY 未配置"
                : null;
    }

    private ModelIdentity identity(String modelId) {
        String normalized = normalize(modelId).toLowerCase(Locale.ROOT);
        for (ModelRule rule : MODEL_RULES) {
            if (normalized.startsWith(rule.prefix())) {
                return new ModelIdentity(rule.provider(), rule.family());
            }
        }
        return new ModelIdentity("Other", "Other");
    }

    private boolean selectableChatModel(String modelId) {
        String normalized = modelId.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("openai-gpt-image-") || normalized.startsWith("gpt-image-")) {
            return false;
        }
        return !normalized.contains("embedding")
                && !normalized.contains("mini-lm")
                && !normalized.contains("mpnet")
                && !normalized.contains("gte-")
                && !normalized.contains("t2v");
    }

    private String embeddingModel() {
        String provider = envOrDefault("EMBEDDING_PROVIDER", "google");
        if ("google".equalsIgnoreCase(provider)) {
            return envOrDefault("GOOGLE_EMBEDDING_MODEL", DEFAULT_GOOGLE_EMBEDDING_MODEL);
        }
        if ("local".equalsIgnoreCase(provider)) {
            return envOrDefault("LOCAL_EMBEDDING_MODEL", DEFAULT_LOCAL_EMBEDDING_MODEL);
        }
        return envOrDefault("OPENAI_EMBEDDING_MODEL", DEFAULT_OPENAI_EMBEDDING_MODEL);
    }

    private String lockedChatModel() {
        return envOrDefault("LOCKED_CHAT_MODEL", DEFAULT_CHAT_MODEL);
    }

    private String fallbackChatModel() {
        return envOrDefault("FALLBACK_CHAT_MODEL", DEFAULT_FALLBACK_CHAT_MODEL);
    }

    private String nvidiaGlmModel() {
        return envOrDefault("NVIDIA_GLM_MODEL", "z-ai/glm4.7");
    }

    private boolean modelSwitchingEnabled() {
        return boolEnv("MODEL_SWITCHING_ENABLED", false);
    }

    private String modelSwitchingStatus() {
        return modelSwitchingEnabled()
                ? Contracts.ModelSwitchingStatuses.AVAILABLE
                : Contracts.ModelSwitchingStatuses.DEVELOPMENT;
    }

    private void requireAuthenticated(String authenticatedUserId) {
        if (normalize(authenticatedUserId).isBlank()) {
            throw SettingsApplicationException.unauthorized("需要登录后访问模型设置");
        }
    }

    private List<String> csv(String name) {
        String raw = env(name);
        if (raw.isBlank()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String item : raw.split(",")) {
            String normalized = normalize(item);
            if (!normalized.isBlank()) {
                values.add(normalized);
            }
        }
        return values;
    }

    private boolean boolEnv(String name, boolean defaultValue) {
        String raw = env(name);
        if (raw.isBlank()) {
            return defaultValue;
        }
        return SetLike.TRUE_VALUES.contains(raw.toLowerCase(Locale.ROOT));
    }

    private String firstEnv(String... names) {
        for (String name : names) {
            String value = env(name);
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private String envOrDefault(String name, String defaultValue) {
        String value = env(name);
        return value.isBlank() ? defaultValue : value;
    }

    private String env(String name) {
        return normalize(environment.getenv(name));
    }

    private String normalize(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private boolean blank(String value) {
        return normalize(value).isBlank();
    }

    private record ModelRule(String prefix, String provider, String family) {
    }

    private record ModelIdentity(String provider, String family) {
    }

    private record ModelProfile(boolean supportsToolCalling, boolean supportsStructuredOutput) {
    }

    private static final class SetLike {
        private static final List<String> TRUE_VALUES = List.of("1", "true", "yes", "on");
    }

    public record ModelOption(String id, String label, String provider, String family) {
    }

    public record ModelConfigResult(
            String currentModel,
            String embeddingModel,
            List<ModelOption> availableModels,
            boolean modelSwitchingEnabled,
            String modelSwitchingStatus,
            String lockedModel
    ) {
    }

    public record ModelHealthResult(
            String chatModel,
            boolean chatModelOk,
            String chatModelError,
            boolean modelSwitchingEnabled,
            String modelSwitchingStatus,
            boolean supportsToolCalling,
            boolean supportsStructuredOutput
    ) {
    }

    public record LangSmithHealthResult(
            String status,
            boolean enabled,
            String project,
            String endpoint,
            boolean hasApiKey,
            boolean sdkAvailable,
            boolean clientReady,
            boolean langChainTracingV2,
            String langChainProject,
            String langChainEndpoint,
            String host,
            String errorType
    ) {
    }
}
