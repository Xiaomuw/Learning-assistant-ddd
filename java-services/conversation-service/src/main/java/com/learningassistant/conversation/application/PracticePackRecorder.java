package com.learningassistant.conversation.application;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.domain.ChatAsyncJob;

public interface PracticePackRecorder {
    void recordGeneratedPack(ChatAsyncJob job, Contracts.AiTaskResult result);
}
