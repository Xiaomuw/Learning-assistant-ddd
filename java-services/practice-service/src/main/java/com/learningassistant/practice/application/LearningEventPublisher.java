package com.learningassistant.practice.application;

import com.learningassistant.practice.domain.PracticeAttempt;

public interface LearningEventPublisher {
    void publishPracticeAttempt(PracticeAttempt attempt);
}
