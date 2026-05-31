package com.learningassistant.mastery.application;

import com.learningassistant.mastery.domain.LearningEvent;
import java.util.List;

public record MasteryEvaluationBatch(
        String userId,
        String sessionId,
        String subjectId,
        String question,
        String clientRequestId,
        List<LearningEvent> events
) {
}
