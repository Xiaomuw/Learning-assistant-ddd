package com.learningassistant.settings.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.ModelConfigResponse;
import com.learningassistant.contracts.generated.Contracts.ModelConfigUpdateRequest;
import com.learningassistant.contracts.generated.Contracts.ModelHealthResponse;
import com.learningassistant.contracts.generated.Contracts.ModelOption;
import com.learningassistant.contracts.generated.Contracts.LangSmithHealthResponse;
import com.learningassistant.settings.application.SettingsApplicationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {
    private final SettingsApplicationService settingsApplicationService;

    public SettingsController(SettingsApplicationService settingsApplicationService) {
        this.settingsApplicationService = settingsApplicationService;
    }

    @GetMapping("/model")
    public ModelConfigResponse modelConfig(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) {
        return toModelConfigResponse(settingsApplicationService.modelConfig(authenticatedUserId));
    }

    @PutMapping("/model")
    public ModelConfigResponse updateModelConfig(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody ModelConfigUpdateRequest request
    ) {
        return toModelConfigResponse(settingsApplicationService.updateModelConfig(
                authenticatedUserId,
                request.chatModel()
        ));
    }

    @GetMapping("/model/health")
    public ModelHealthResponse modelHealth(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestParam(name = "chat_model", required = false) String chatModel
    ) {
        return toModelHealthResponse(settingsApplicationService.modelHealth(authenticatedUserId, chatModel));
    }

    @GetMapping("/observability/langsmith/health")
    public LangSmithHealthResponse langSmithHealth(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) {
        return toLangSmithHealthResponse(settingsApplicationService.langSmithHealth(authenticatedUserId));
    }

    private static ModelConfigResponse toModelConfigResponse(SettingsApplicationService.ModelConfigResult result) {
        return new ModelConfigResponse(
                result.availableModels().stream().map(SettingsController::toModelOption).toList(),
                result.currentModel(),
                result.embeddingModel(),
                result.lockedModel(),
                result.modelSwitchingEnabled(),
                result.modelSwitchingStatus()
        );
    }

    private static ModelOption toModelOption(SettingsApplicationService.ModelOption result) {
        return new ModelOption(result.family(), result.id(), result.label(), result.provider());
    }

    private static ModelHealthResponse toModelHealthResponse(SettingsApplicationService.ModelHealthResult result) {
        return new ModelHealthResponse(
                result.chatModel(),
                result.chatModelError(),
                result.chatModelOk(),
                result.modelSwitchingEnabled(),
                result.modelSwitchingStatus(),
                result.supportsStructuredOutput(),
                result.supportsToolCalling()
        );
    }

    private static LangSmithHealthResponse toLangSmithHealthResponse(SettingsApplicationService.LangSmithHealthResult result) {
        return new LangSmithHealthResponse(
                result.clientReady(),
                result.enabled(),
                result.endpoint(),
                result.errorType(),
                result.hasApiKey(),
                result.host(),
                result.langChainEndpoint(),
                result.langChainProject(),
                result.langChainTracingV2(),
                result.project(),
                result.sdkAvailable(),
                result.status()
        );
    }
}
