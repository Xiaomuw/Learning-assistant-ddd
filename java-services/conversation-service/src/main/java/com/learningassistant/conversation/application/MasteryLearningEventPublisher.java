package com.learningassistant.conversation.application;

import com.learningassistant.conversation.domain.ChatAsyncJob;
import java.util.List;
import java.util.Map;

public interface MasteryLearningEventPublisher {
    void publishLearningEvents(ChatAsyncJob job, List<Map<String, Object>> learningEvents);
}
