package com.learningassistant.mastery.domain;

import java.time.Instant;
import java.util.List;

public interface LearningEventRepository {
    boolean appendIfAbsent(LearningEvent event);

    List<LearningEvent> listPendingMasteryEvaluation(int limit);

    List<LearningEvent> listPendingMasteryEvaluation(String userId, String subjectId, int limit);

    void markMasteryEvaluationRequested(List<String> eventIds, Instant requestedAt);
}
