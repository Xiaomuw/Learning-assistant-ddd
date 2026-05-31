package com.learningassistant.identity.application;

public record UserProfileUpdate(
        String displayName,
        String agentStyleName,
        String agentStylePrompt,
        Boolean onboardingCompleted
) {
}
