package com.learningassistant.conversation.domain;

import com.learningassistant.contracts.ai.AiTaskType;
import com.learningassistant.contracts.ai.SourcePolicy;

public record RouteDecision(
        BoundaryRoute route,
        AiTaskType targetTaskType,
        boolean bypassAi,
        boolean allowWeb,
        SourcePolicy sourcePolicy,
        String questionType,
        String reason
) {
    public boolean requiresAi() {
        return !bypassAi && targetTaskType != null;
    }
}
