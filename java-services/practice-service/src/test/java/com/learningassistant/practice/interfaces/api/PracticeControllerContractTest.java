package com.learningassistant.practice.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.LatestQuizResponse;
import com.learningassistant.contracts.generated.Contracts.PracticeAttemptRequest;
import com.learningassistant.contracts.generated.Contracts.PracticeAttemptResponse;
import com.learningassistant.contracts.generated.Contracts.PracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.PracticePackResponse;
import com.learningassistant.contracts.generated.Contracts.PracticeRecommendationsResponse;
import com.learningassistant.practice.application.PracticeApplicationService;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

class PracticeControllerContractTest {
    private final PracticeApplicationService practiceApplicationService = mock(PracticeApplicationService.class);
    private final PracticeController controller = new PracticeController(practiceApplicationService);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicPracticeRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                PracticeController.class.getMethod(
                        "practiceRecommendations",
                        String.class,
                        String.class,
                        String.class,
                        int.class
                ),
                Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS
        );
        assertRoute(
                PracticeController.class.getMethod("latestQuiz", String.class, String.class, String.class),
                Contracts.PublicApiOperations.LATEST_QUIZ
        );
        assertRoute(
                PracticeController.class.getMethod("createPracticePack", String.class, PracticePackRequest.class),
                Contracts.PublicApiOperations.CREATE_PRACTICE_PACK
        );
        assertRoute(
                PracticeController.class.getMethod(
                        "submitPracticeAttempt",
                        String.class,
                        PracticeAttemptRequest.class
                ),
                Contracts.PublicApiOperations.SUBMIT_PRACTICE_ATTEMPT
        );
    }

    @Test
    void latestQuizUsesGeneratedResponseContract() throws Exception {
        when(practiceApplicationService.latestQuiz("u1", "u1", "computer-network")).thenReturn(
                new PracticeApplicationService.LatestQuizBundle(
                        "s1",
                        "computer-network",
                        List.of(Map.of(
                                "question_id", "q1",
                                "question", "栈是什么？",
                                "adaptive_score", 0.82
                        ))
                )
        );

        LatestQuizResponse response = controller.latestQuiz("u1", "u1", "computer-network");
        Map<String, Object> payload = toMap(response);

        verify(practiceApplicationService).latestQuiz("u1", "u1", "computer-network");
        assertThat(payload).containsEntry("session_id", "s1");
        assertThat(payload).containsEntry("subject_id", "computer-network");
        assertThat(response.quizItems()).singleElement().satisfies(item ->
                assertThat(item.questionId()).isEqualTo("q1")
        );
        assertThat(response.quizItems().getFirst().additionalProperties()).containsEntry("adaptive_score", 0.82);
    }

    @Test
    void recommendationsUseGeneratedResponseContract() throws Exception {
        when(practiceApplicationService.recommendations("u1", "u1", "data-structure", 2)).thenReturn(
                new PracticeApplicationService.PracticeRecommendations(
                        "data-structure",
                        List.of(Map.of("question_id", "q1"), Map.of("question_id", "q2"))
                )
        );

        PracticeRecommendationsResponse response = controller.practiceRecommendations(
                "u1",
                "u1",
                "data-structure",
                2
        );
        Map<String, Object> payload = toMap(response);

        assertThat(payload).containsEntry("subject_id", "data-structure");
        assertThat(response.items()).hasSize(2);
    }

    @Test
    void createPracticePackUsesGeneratedRequestAndResponseContract() throws Exception {
        PracticePackRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "subject_id": "data-structure",
                  "request_text": "栈练习",
                  "current_practice_question": {"question_id": "q0", "adaptive_hint": "focus-stack"},
                  "last_practice_pack": [{"question_id": "q-old", "prior_attempt_state": "missed"}],
                  "context": {"source": "h5"},
                  "client_request_id": "client-pack-1"
                }
                """, PracticePackRequest.class);
        when(practiceApplicationService.createPack(
                "u1",
                "u1",
                "s1",
                "data-structure",
                "栈练习",
                Map.of("question_id", "q0", "adaptive_hint", "focus-stack"),
                List.of(Map.of("question_id", "q-old", "prior_attempt_state", "missed")),
                Map.of("source", "h5"),
                "client-pack-1"
        )).thenReturn(new PracticeApplicationService.PracticePackResult(
                "data-structure",
                Map.of("action", "generate_practice_pack", "notebook_id", "data-structure"),
                Map.of(),
                List.of(Map.of("question_id", "q1", "adaptive_score", 0.91)),
                Map.of(
                        "status", Contracts.PracticeGenerationStatuses.COMPLETED,
                        "quality_bucket", "gold"
                ),
                List.of(),
                "已生成练习题包。"
        ));

        PracticePackResponse response = controller.createPracticePack("u1", request);
        Map<String, Object> payload = toMap(response);

        verify(practiceApplicationService).createPack(
                "u1",
                "u1",
                "s1",
                "data-structure",
                "栈练习",
                Map.of("question_id", "q0", "adaptive_hint", "focus-stack"),
                List.of(Map.of("question_id", "q-old", "prior_attempt_state", "missed")),
                Map.of("source", "h5"),
                "client-pack-1"
        );
        assertThat(payload).containsEntry("subject_id", "data-structure");
        assertThat(payload).containsEntry("message", "已生成练习题包。");
        assertThat(payload).containsKeys("quiz_request", "generation_status");
        assertThat(response.generationStatus().status()).isEqualTo(Contracts.PracticeGenerationStatuses.COMPLETED);
        assertThat(mapValue(payload.get("generation_status"))).containsEntry("quality_bucket", "gold");
        assertThat(response.quizRequest().additionalProperties()).containsEntry("notebook_id", "data-structure");
        assertThat(response.items()).singleElement().satisfies(item ->
                assertThat(item.questionId()).isEqualTo("q1")
        );
        assertThat(response.items().getFirst().additionalProperties()).containsEntry("adaptive_score", 0.91);
    }

    @Test
    void submitPracticeAttemptUsesGeneratedRequestAndResponseContract() throws Exception {
        PracticeAttemptRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "subject_id": "data-structure",
                  "quiz_item": {"question_id": "q1", "question": "栈的特点是什么？", "attempt_hint": "LIFO"},
                  "selected_option": "A",
                  "client_request_id": "client-attempt-1"
                }
                """, PracticeAttemptRequest.class);
        when(practiceApplicationService.submitAttempt(
                "u1",
                "u1",
                "s1",
                "data-structure",
                Map.of("question_id", "q1", "question", "栈的特点是什么？", "attempt_hint", "LIFO"),
                "A",
                "client-attempt-1"
        )).thenReturn(new PracticeApplicationService.PracticeAttemptResult(
                true,
                "A",
                "A",
                "解析文本",
                Map.of("A", "正确"),
                Map.of("weak_points", List.of()),
                Map.of(),
                Map.of("status", "queued"),
                "回答正确，继续保持。",
                Contracts.PracticeAttemptAnalysisStatuses.QUEUED
        ));

        PracticeAttemptResponse response = controller.submitPracticeAttempt("u1", request);
        Map<String, Object> payload = toMap(response);

        verify(practiceApplicationService).submitAttempt(
                "u1",
                "u1",
                "s1",
                "data-structure",
                Map.of("question_id", "q1", "question", "栈的特点是什么？", "attempt_hint", "LIFO"),
                "A",
                "client-attempt-1"
        );
        assertThat(payload).containsEntry("is_correct", true);
        assertThat(payload).containsEntry("selected_option", "A");
        assertThat(payload).containsEntry("analysis_status", Contracts.PracticeAttemptAnalysisStatuses.QUEUED);
        assertThat(payload).containsKeys("option_rationales", "mastery_evaluation");
        assertThat(payload).containsEntry("mastery_evaluation", null);
    }

    @Test
    void submitPracticeAttemptPreservesCompleteMasteryEvaluationContract() throws Exception {
        PracticeAttemptRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "subject_id": "data-structure",
                  "quiz_item": {"question_id": "q1", "question": "栈的特点是什么？"},
                  "selected_option": "A"
                }
                """, PracticeAttemptRequest.class);
        Map<String, Object> masteryEvaluation = completeMasteryEvaluation();
        when(practiceApplicationService.submitAttempt(
                "u1",
                "u1",
                "s1",
                "data-structure",
                Map.of("question_id", "q1", "question", "栈的特点是什么？"),
                "A",
                null
        )).thenReturn(new PracticeApplicationService.PracticeAttemptResult(
                true,
                "A",
                "A",
                "解析文本",
                Map.of("A", "正确"),
                Map.of("weak_points", List.of()),
                Map.of(),
                masteryEvaluation,
                "掌握稳定。",
                Contracts.PracticeAttemptAnalysisStatuses.COMPLETED
        ));

        PracticeAttemptResponse response = controller.submitPracticeAttempt("u1", request);
        Map<String, Object> payload = toMap(response);

        assertThat(payload.get("mastery_evaluation")).isInstanceOf(Map.class);
        Map<String, Object> masteryPayload = objectMapper.convertValue(payload.get("mastery_evaluation"), new TypeReference<>() {});
        assertThat(masteryPayload)
                .containsEntry("mastery_level", Contracts.KnowledgeMasteryLevels.MASTERED)
                .containsEntry("knowledge_point", "栈");
    }

    @Test
    void submitPracticeAttemptDropsMalformedMasteryEvaluationContract() throws Exception {
        PracticeAttemptRequest invalidAnswerTypeRequest = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "subject_id": "data-structure",
                  "quiz_item": {"question_id": "q1", "question": "栈的特点是什么？"},
                  "selected_option": "A",
                  "client_request_id": "invalid-answer-type"
                }
                """, PracticeAttemptRequest.class);
        Map<String, Object> invalidAnswerType = completeMasteryEvaluation();
        invalidAnswerType.put("answer_type", "essay");
        when(practiceApplicationService.submitAttempt(
                "u1",
                "u1",
                "s1",
                "data-structure",
                Map.of("question_id", "q1", "question", "栈的特点是什么？"),
                "A",
                "invalid-answer-type"
        )).thenReturn(new PracticeApplicationService.PracticeAttemptResult(
                true,
                "A",
                "A",
                "解析文本",
                Map.of("A", "正确"),
                Map.of("weak_points", List.of()),
                Map.of(),
                invalidAnswerType,
                "掌握稳定。",
                Contracts.PracticeAttemptAnalysisStatuses.COMPLETED
        ));

        Map<String, Object> invalidAnswerPayload = toMap(
                controller.submitPracticeAttempt("u1", invalidAnswerTypeRequest)
        );

        assertThat(invalidAnswerPayload).containsEntry("mastery_evaluation", null);

        PracticeAttemptRequest invalidBreakdownRequest = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "subject_id": "data-structure",
                  "quiz_item": {"question_id": "q1", "question": "栈的特点是什么？"},
                  "selected_option": "A",
                  "client_request_id": "invalid-score-breakdown"
                }
                """, PracticeAttemptRequest.class);
        Map<String, Object> invalidBreakdown = completeMasteryEvaluation();
        invalidBreakdown.put("score_breakdown", Map.of(
                "accuracy", 1.0,
                "completeness", 1.0,
                "understanding_depth", 0.8,
                "confidence", 0.9,
                "rag_doc_count", 2,
                "low_confidence", false
        ));
        when(practiceApplicationService.submitAttempt(
                "u1",
                "u1",
                "s1",
                "data-structure",
                Map.of("question_id", "q1", "question", "栈的特点是什么？"),
                "A",
                "invalid-score-breakdown"
        )).thenReturn(new PracticeApplicationService.PracticeAttemptResult(
                true,
                "A",
                "A",
                "解析文本",
                Map.of("A", "正确"),
                Map.of("weak_points", List.of()),
                Map.of(),
                invalidBreakdown,
                "掌握稳定。",
                Contracts.PracticeAttemptAnalysisStatuses.COMPLETED
        ));

        Map<String, Object> invalidBreakdownPayload = toMap(
                controller.submitPracticeAttempt("u1", invalidBreakdownRequest)
        );

        assertThat(invalidBreakdownPayload).containsEntry("mastery_evaluation", null);
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return (Map<String, Object>) value;
    }

    private Map<String, Object> completeMasteryEvaluation() {
        Map<String, Object> masteryEvaluation = new LinkedHashMap<>();
        masteryEvaluation.put("subject_id", "data-structure");
        masteryEvaluation.put("knowledge_point", "栈");
        masteryEvaluation.put("answer_type", "mcq");
        masteryEvaluation.put("normalized_answer", "A");
        masteryEvaluation.put("is_correct", true);
        masteryEvaluation.put("score", 1.0);
        masteryEvaluation.put("mastery_score", 0.82);
        masteryEvaluation.put("mastery_level", Contracts.KnowledgeMasteryLevels.MASTERED);
        masteryEvaluation.put("weak_points", List.of());
        masteryEvaluation.put("feedback", "掌握稳定。");
        masteryEvaluation.put("score_breakdown", Map.of(
                "accuracy", 1.0,
                "completeness", 1.0,
                "understanding_depth", 0.8,
                "confidence", 0.9,
                "rag_doc_count", 2,
                "low_confidence", false,
                "issues", List.of()
        ));
        masteryEvaluation.put("retrieval_diagnosis", "ok");
        masteryEvaluation.put("reference_doc_count", 2);
        return masteryEvaluation;
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(methodPath(method, operation.method())).containsExactly(operation.path());
        assertPathVariableNames(method, operation);
        assertRequestParamNames(method, operation);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
            );
            case "POST" -> mappingPath(
                    method.getAnnotation(PostMapping.class).value(),
                    method.getAnnotation(PostMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        return value.length == 0 ? path : value;
    }

    private void assertPathVariableNames(Method method, Contracts.ApiOperation operation) {
        List<String> pathVariableNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(PathVariable.class)))
                .map(this::pathVariableName)
                .toList();

        assertThat(pathVariableNames).containsExactlyElementsOf(operation.pathParameters());
    }

    private void assertRequestParamNames(Method method, Contracts.ApiOperation operation) {
        List<String> requestParamNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(RequestParam.class)))
                .map(this::requestParamName)
                .toList();

        assertThat(requestParamNames).containsExactlyInAnyOrderElementsOf(operation.queryParameters());
    }

    private String pathVariableName(PathVariable annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }

    private String requestParamName(RequestParam annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }
}
