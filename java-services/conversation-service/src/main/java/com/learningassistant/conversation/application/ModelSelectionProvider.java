package com.learningassistant.conversation.application;

public interface ModelSelectionProvider {
    ModelSelection selectForUser(String userId);
}
