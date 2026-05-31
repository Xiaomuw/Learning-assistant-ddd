package com.learningassistant.contracts.chat;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChatRequest(
        @NotBlank String userId,
        @NotBlank String sessionId,
        @NotBlank @Size(max = 2000) String question,
        String subjectId,
        Boolean thinkingMode,
        Boolean allowWeb,
        @Size(max = 160) String clientRequestId
) {
    public String notebookId() {
        return subjectId == null || subjectId.isBlank() ? "data-structure" : subjectId;
    }

    public boolean webAllowedByClient() {
        return Boolean.TRUE.equals(allowWeb);
    }
}
