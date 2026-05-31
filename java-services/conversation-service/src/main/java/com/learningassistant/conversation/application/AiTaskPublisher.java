package com.learningassistant.conversation.application;

import com.learningassistant.contracts.ai.AiTaskCommand;

public interface AiTaskPublisher {
    void publish(AiTaskCommand command);
}
