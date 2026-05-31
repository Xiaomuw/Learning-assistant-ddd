package com.learningassistant.contracts.ai;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record AiTaskCommand(
        @NotBlank String taskId,
        @NotBlank String requestId,
        String clientRequestId,
        @NotBlank String userId,
        @NotBlank String sessionId,
        @NotBlank String notebookId,
        @NotNull AiTaskType taskType,
        @NotNull SourcePolicy sourcePolicy,
        boolean allowWeb,
        @NotBlank String question,
        String chatModel,
        @NotNull Map<String, Object> payload,
        @Min(1000) long deadlineMs,
        @NotNull Map<String, Object> traceContext
) {
}
