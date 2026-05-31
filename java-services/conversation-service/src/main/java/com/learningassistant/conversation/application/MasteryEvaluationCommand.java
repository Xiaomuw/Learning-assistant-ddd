package com.learningassistant.conversation.application;

import java.util.Map;

public record MasteryEvaluationCommand(
        String userId,
        String sessionId,
        String notebookId,
        String question,
        String clientRequestId,
        Map<String, Object> payload
) {
}
