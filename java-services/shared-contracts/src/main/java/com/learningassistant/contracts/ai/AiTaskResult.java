package com.learningassistant.contracts.ai;

import com.learningassistant.contracts.generated.Contracts;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

public record AiTaskResult(
        @NotBlank String taskId,
        @NotBlank String status,
        @NotNull Map<String, Object> finalResponse,
        @NotNull List<Map<String, Object>> quizItems,
        @NotNull List<Map<String, Object>> learningEvents,
        @NotNull Map<String, Object> toolInvocationTrace,
        @NotNull List<String> evidenceRefs,
        @NotNull Map<String, Object> externalEvidenceJudgement,
        Map<String, Object> error,
        @NotNull Map<String, Object> metrics
) {
    public boolean completed() {
        return Contracts.AiTaskResultStatuses.COMPLETED.equals(status);
    }
}
