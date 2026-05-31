package com.learningassistant.identity.application;

public record UserProfileView(
        String userId,
        String displayName,
        String agentStyleName,
        String agentStylePrompt,
        boolean onboardingCompleted
) {
}
