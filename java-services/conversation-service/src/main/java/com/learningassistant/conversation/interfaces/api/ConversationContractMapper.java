package com.learningassistant.conversation.interfaces.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.chat.ChatJobResponse;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.chat.MemoryPayload;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.ChatApplicationService.DeleteSessionResult;
import com.learningassistant.conversation.application.ChatSessionView;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

final class ConversationContractMapper {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private ConversationContractMapper() {
    }

    static ChatRequest toApplicationRequest(Contracts.ChatRequest request) {
        return toApplicationRequest(request, null);
    }

    static ChatRequest toApplicationRequest(Contracts.ChatRequest request, String fallbackClientRequestId) {
        if (request == null) {
            throw new IllegalArgumentException("request body 不能为空");
        }
        String question = requireText(request.question(), "question");
        if (question.length() > 2000) {
            throw new IllegalArgumentException("question 不能超过 2000 个字符");
        }
        String clientRequestId = text(request.clientRequestId());
        if (clientRequestId.isBlank()) {
            clientRequestId = text(fallbackClientRequestId);
        }
        if (clientRequestId.length() > 160) {
            throw new IllegalArgumentException("client_request_id 不能超过 160 个字符");
        }
        return new ChatRequest(
                requireText(request.userId(), "user_id"),
                requireText(request.sessionId(), "session_id"),
                question,
                request.subjectId(),
                request.thinkingMode(),
                request.allowWeb(),
                clientRequestId.isBlank() ? null : clientRequestId
        );
    }

    static Contracts.ChatResponse chatResponse(ChatResponse response) {
        if (response == null) {
            return null;
        }
        return new Contracts.ChatResponse(
                response.degraded(),
                response.executionMode(),
                response.explanation(),
                response.externalToolCalls(),
                response.fallbackModelId(),
                response.fallbackReason(),
                response.fallbackUsed(),
                response.finalAnswer(),
                response.jobId(),
                memory(response.memory()),
                response.modelAttempts(),
                response.modelLatencyMs(),
                response.primaryModelId(),
                response.questionType(),
                quizClarification(response.quizClarification()),
                quizItems(response.quizItems()),
                quizRequest(response.quizRequest()),
                response.reasoningSummary(),
                response.requestId(),
                response.retryAfterMs(),
                response.retryable(),
                response.route(),
                response.selectedModelProfile(),
                response.sessionId(),
                response.sourceUsage(),
                response.status(),
                response.streamingDegradedReason(),
                response.streamingMode(),
                response.streamingTokenCount(),
                response.toolCalls(),
                response.toolInvocationTrace(),
                response.traceRecords(),
                response.webSearchAttempted(),
                response.webSearchError(),
                response.webSearchUsed()
        );
    }

    static Contracts.ChatJobResponse chatJobResponse(ChatJobResponse response) {
        return new Contracts.ChatJobResponse(
                response.error(),
                response.jobId(),
                response.requestId(),
                chatResponse(response.response()),
                response.retryAfterMs(),
                response.retryable(),
                response.status()
        );
    }

    static Contracts.ChatSession chatSession(ChatSessionView view) {
        return new Contracts.ChatSession(
                instantString(view.createdAt()),
                view.id(),
                quizItems(view.latestQuiz()),
                view.messages(),
                sessionMemory(view.sessionMemory()),
                view.subjectId(),
                view.title(),
                instantString(view.updatedAt()),
                view.userId()
        );
    }

    static Contracts.MessageResponse messageResponse(DeleteSessionResult result) {
        return new Contracts.MessageResponse(result == null ? "" : result.message());
    }

    private static Contracts.SessionMemory sessionMemory(Map<String, Object> value) {
        Map<String, Object> payload = value == null ? Map.of() : value;
        return new Contracts.SessionMemory(
                text(payload.get("active_topic")),
                text(payload.get("current_goal")),
                text(payload.get("last_question_type")),
                text(payload.get("last_updated_at")),
                stringList(payload.get("open_loops")),
                stringList(payload.get("resolved_points")),
                text(payload.get("summary_text"))
        );
    }

    private static List<Contracts.QuizItem> quizItems(List<Map<String, Object>> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(item -> item != null && !item.isEmpty())
                .map(item -> OBJECT_MAPPER.convertValue(item, Contracts.QuizItem.class))
                .toList();
    }

    private static Contracts.QuizRequestResolution quizRequest(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(value, Contracts.QuizRequestResolution.class);
    }

    private static Contracts.QuizClarificationPanel quizClarification(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(value, Contracts.QuizClarificationPanel.class);
    }

    private static Contracts.Memory memory(MemoryPayload memory) {
        MemoryPayload payload = memory == null ? MemoryPayload.empty() : memory;
        return new Contracts.Memory(
                payload.errorCount(),
                payload.lastSession(),
                payload.recentTopics(),
                payload.weakPoints()
        );
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> raw)) {
            return List.of();
        }
        return raw.stream()
                .filter(item -> item != null && !String.valueOf(item).isBlank())
                .map(String::valueOf)
                .toList();
    }

    private static String requireText(String value, String fieldName) {
        String normalized = text(value);
        if (normalized.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 不能为空");
        }
        return normalized;
    }

    private static String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private static String instantString(Instant instant) {
        return instant == null ? null : DateTimeFormatter.ISO_INSTANT.format(instant);
    }
}
