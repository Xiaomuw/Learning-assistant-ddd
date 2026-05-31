package com.learningassistant.practice.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.GeneratedPracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackResponse;
import com.learningassistant.practice.application.PracticeApplicationService;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

class InternalPracticeControllerTest {
    private final PracticeApplicationService practiceApplicationService = mock(PracticeApplicationService.class);
    private final InternalPracticeController controller = new InternalPracticeController(practiceApplicationService);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void internalPracticeRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                InternalPracticeController.class.getMethod(
                        "createPracticePackInternal",
                        String.class,
                        InternalPracticePackRequest.class
                ),
                Contracts.InternalApiOperations.CREATE_PRACTICE_PACK_INTERNAL
        );
        assertRoute(
                InternalPracticeController.class.getMethod(
                        "persistGeneratedPracticePack",
                        String.class,
                        GeneratedPracticePackRequest.class
                ),
                Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK
        );
    }

    @Test
    void createPracticePackUsesGeneratedInternalRequestContract() throws Exception {
        InternalPracticePackRequest request = objectMapper.readValue("""
                {
	                  "user_id": "u1",
	                  "session_id": "s1",
	                  "subject_id": "data-structure",
	                  "request_text": "栈和队列练习",
		                  "current_practice_question": {"question_id": "q-current", "adaptive_hint": "queue"},
		                  "last_practice_pack": [{"question_id": "q-old", "prior_attempt_state": "missed"}],
	                  "context": {"source": "internal-finalizer"},
	                  "client_request_id": "internal-pack-1"
	                }
	                """, InternalPracticePackRequest.class);
        when(practiceApplicationService.createPack(
                "u1",
                "u1",
                "s1",
                "data-structure",
                "栈和队列练习",
                Map.of("question_id", "q-current", "adaptive_hint", "queue"),
                List.of(Map.of("question_id", "q-old", "prior_attempt_state", "missed")),
                Map.of("source", "internal-finalizer"),
                "internal-pack-1"
        )).thenReturn(new PracticeApplicationService.PracticePackResult(
                "data-structure",
                Map.of("topic", "栈和队列", "notebook_id", "data-structure"),
                Map.of(),
                List.of(Map.of("question_id", "q1", "adaptive_score", 0.77)),
                Map.of("status", Contracts.PracticeGenerationStatuses.COMPLETED),
                List.of(),
                "已生成"
        ));

        InternalPracticePackResponse response = controller.createPracticePackInternal("u1", request);

        verify(practiceApplicationService).createPack(
                "u1",
                "u1",
                "s1",
                "data-structure",
                "栈和队列练习",
                Map.of("question_id", "q-current", "adaptive_hint", "queue"),
                List.of(Map.of("question_id", "q-old", "prior_attempt_state", "missed")),
                Map.of("source", "internal-finalizer"),
                "internal-pack-1"
        );
        assertThat(response.subjectId()).isEqualTo("data-structure");
        assertThat(response.quizRequest().topic()).isEqualTo("栈和队列");
        assertThat(response.quizRequest().additionalProperties()).containsEntry("notebook_id", "data-structure");
        assertThat(response.generationStatus().status()).isEqualTo(Contracts.PracticeGenerationStatuses.COMPLETED);
        assertThat(response.items()).singleElement().satisfies(item ->
                assertThat(item.questionId()).isEqualTo("q1")
        );
        assertThat(response.items().getFirst().additionalProperties()).containsEntry("adaptive_score", 0.77);
    }

    @Test
    void persistGeneratedPracticePackUsesGeneratedRequestContract() throws Exception {
        GeneratedPracticePackRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "subject_id": "data-structure",
                  "request_text": "栈和队列练习",
                  "client_request_id": "ai-task-1",
	                  "quiz_request": {"difficulty": "medium", "notebook_id": "data-structure"},
	                  "items": [{"question_id": "q1", "question": "栈的特点是什么？", "graph_score": 0.91}],
                  "generation_status": {"status": "completed", "quality_bucket": "gold"},
                  "errors": [],
                  "message": "已生成"
                }
                """, GeneratedPracticePackRequest.class);
        assertThat(request.generationStatus().status()).isEqualTo(Contracts.PracticeGenerationStatuses.COMPLETED);
        assertThat(request.generationStatus().additionalProperties()).containsEntry("quality_bucket", "gold");
        assertThat(request.quizRequest().additionalProperties()).containsEntry("notebook_id", "data-structure");
        assertThat(request.items().getFirst().additionalProperties()).containsEntry("graph_score", 0.91);
        when(practiceApplicationService.persistGeneratedPack(
                "u1",
                "u1",
                "s1",
                "data-structure",
                "栈和队列练习",
                "ai-task-1",
                Map.of("difficulty", "medium", "notebook_id", "data-structure"),
                List.of(Map.of("question_id", "q1", "question", "栈的特点是什么？", "graph_score", 0.91)),
                Map.of(
                        "status", Contracts.PracticeGenerationStatuses.COMPLETED,
                        "quality_bucket", "gold"
                ),
                List.of(),
                "已生成"
        )).thenReturn(new PracticeApplicationService.PracticePackResult(
                "data-structure",
                Map.of("difficulty", "medium", "notebook_id", "data-structure"),
                Map.of(),
                List.of(Map.of("question_id", "q1", "graph_score", 0.91)),
                Map.of(
                        "status", Contracts.PracticeGenerationStatuses.COMPLETED,
                        "quality_bucket", "gold"
                ),
                List.of(),
                "已生成"
        ));

        InternalPracticePackResponse response = controller.persistGeneratedPracticePack("u1", request);

        verify(practiceApplicationService).persistGeneratedPack(
                "u1",
                "u1",
                "s1",
                "data-structure",
                "栈和队列练习",
                "ai-task-1",
                Map.of("difficulty", "medium", "notebook_id", "data-structure"),
                List.of(Map.of("question_id", "q1", "question", "栈的特点是什么？", "graph_score", 0.91)),
                Map.of(
                        "status", Contracts.PracticeGenerationStatuses.COMPLETED,
                        "quality_bucket", "gold"
                ),
                List.of(),
                "已生成"
        );
        assertThat(response.subjectId()).isEqualTo("data-structure");
        assertThat(response.generationStatus().status()).isEqualTo(Contracts.PracticeGenerationStatuses.COMPLETED);
        assertThat(response.generationStatus().additionalProperties()).containsEntry("quality_bucket", "gold");
        assertThat(response.quizRequest().additionalProperties()).containsEntry("notebook_id", "data-structure");
        assertThat(response.items()).singleElement().satisfies(item ->
                assertThat(item.questionId()).isEqualTo("q1")
        );
        assertThat(response.items().getFirst().additionalProperties()).containsEntry("graph_score", 0.91);
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(prefixedMethodPath(method, operation.method())).containsExactly(operation.path());
        assertThat(operation.pathParameters()).isEmpty();
        assertThat(operation.queryParameters()).isEmpty();
    }

    private String[] prefixedMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                InternalPracticeController.class.getAnnotation(RequestMapping.class).value(),
                InternalPracticeController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> prefix + path)
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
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
}
