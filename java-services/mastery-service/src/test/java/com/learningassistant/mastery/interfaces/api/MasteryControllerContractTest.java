package com.learningassistant.mastery.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.KnowledgeMasteryResponse;
import com.learningassistant.contracts.generated.Contracts.LearningCenterResponse;
import com.learningassistant.contracts.generated.Contracts.Memory;
import com.learningassistant.mastery.application.MasteryApplicationService;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

class MasteryControllerContractTest {
    private final MasteryApplicationService masteryApplicationService = mock(MasteryApplicationService.class);
    private final MasteryController controller = new MasteryController(masteryApplicationService);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicMasteryRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                MasteryController.class.getMethod("memory", String.class, String.class),
                Contracts.PublicApiOperations.USER_MEMORY
        );
        assertRoute(
                MasteryController.class.getMethod(
                        "knowledgeMastery",
                        String.class,
                        String.class,
                        String.class,
                        int.class
                ),
                Contracts.PublicApiOperations.KNOWLEDGE_MASTERY
        );
        assertRoute(
                MasteryController.class.getMethod("learningCenter", String.class, String.class, String.class),
                Contracts.PublicApiOperations.LEARNING_CENTER
        );
    }

    @Test
    void memoryUsesGeneratedResponseContract() throws Exception {
        when(masteryApplicationService.memory("u1", "u1")).thenReturn(
                new MasteryApplicationService.MemoryView(
                        List.of("HTTP"),
                        Map.of("HTTP", 2),
                        List.of("HTTP", "TCP"),
                        "s1"
                )
        );

        Memory response = controller.memory("u1", "u1");
        Map<String, Object> payload = toMap(response);

        verify(masteryApplicationService).memory("u1", "u1");
        assertThat(payload).containsEntry("last_session", "s1");
        assertThat(payload).containsKeys("weak_points", "error_count", "recent_topics");
        assertThat(response.weakPoints()).containsExactly("HTTP");
    }

    @Test
    void knowledgeMasteryUsesGeneratedStructuredItemContract() throws Exception {
        when(masteryApplicationService.knowledgeMastery("u1", "u1", "computer-network", 10)).thenReturn(
                new MasteryApplicationService.KnowledgeMasteryResult(
                        "u1",
                        "computer-network",
                        List.of(new MasteryApplicationService.KnowledgeMasteryItem(
                                "u1",
                                "computer-network",
                                "HTTP",
                                "chapter-1",
                                "topic-1",
                                "cn-http",
                                "HTTP 协议",
                                "mapped",
                                3,
                                2,
                                1,
                                1,
                                55.0,
                                "weak",
                                "2026-05-16T00:00:00Z",
                                "2026-05-16T01:00:00Z",
                                "2026-05-16T02:00:00Z"
                        ))
                )
        );

        KnowledgeMasteryResponse response = controller.knowledgeMastery(
                "u1",
                "u1",
                "computer-network",
                10
        );
        Map<String, Object> payload = toMap(response);

        verify(masteryApplicationService).knowledgeMastery("u1", "u1", "computer-network", 10);
        assertThat(payload).containsEntry("user_id", "u1");
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.knowledgePoint()).isEqualTo("HTTP");
            assertThat(item.conceptId()).isEqualTo("cn-http");
            assertThat(item.masteryScore()).isEqualTo(55.0);
        });
    }

    @Test
    void learningCenterUsesGeneratedNestedResponseContract() throws Exception {
        when(masteryApplicationService.learningCenter("u1", "u1", "computer-network")).thenReturn(
                new MasteryApplicationService.LearningCenterResult(
                        "graph",
                        "2026-05-16T02:00:00Z",
                        new MasteryApplicationService.LearningCenterNextMove(
                                "review_weak",
                                "chapter-1",
                                "第一章",
                                "cn-http",
                                "HTTP 协议",
                                0.55,
                                "优先复习掌握度较低的知识点",
                                "review_weak",
                                "weak",
                                "computer-network",
                                "computer-network",
                                "topic-1",
                                "综合"
                        ),
                        "computer-network",
                        List.of(subjectNode()),
                        "u1"
                )
        );

        LearningCenterResponse response = controller.learningCenter(
                "u1",
                "u1",
                "computer-network"
        );
        Map<String, Object> payload = toMap(response);

        verify(masteryApplicationService).learningCenter("u1", "u1", "computer-network");
        assertThat(payload).containsEntry("facts_source", Contracts.LearningCenterFactSources.GRAPH);
        assertThat(response.subjects()).singleElement().satisfies(subject -> {
            assertThat(subject.subjectId()).isEqualTo("computer-network");
            assertThat(subject.chapters()).singleElement().satisfies(chapter ->
                    assertThat(chapter.topics()).singleElement().satisfies(topic ->
                            assertThat(topic.concepts()).singleElement().satisfies(concept ->
                                    assertThat(concept.conceptId()).isEqualTo("cn-http")
                            )
                    )
            );
        });
        assertThat(response.nextMove().action()).isEqualTo("review_weak");
    }

    private MasteryApplicationService.LearningCenterSubject subjectNode() {
        MasteryApplicationService.LearningCenterStatusCounts statusCounts =
                new MasteryApplicationService.LearningCenterStatusCounts(0, 1, 0, 0);
        MasteryApplicationService.LearningCenterConcept concept = new MasteryApplicationService.LearningCenterConcept(
                List.of(),
                2,
                "chapter-1",
                "cn-http",
                "HTTP 协议",
                1,
                1.0,
                "medium",
                "medium",
                "2026-05-16T01:00:00Z",
                55.0,
                0.55,
                List.of(),
                2,
                "weak",
                statusCounts,
                "computer-network",
                "tested",
                true,
                "topic-1",
                "2026-05-16T02:00:00Z",
                1,
                1
        );
        MasteryApplicationService.LearningCenterTopic topic = new MasteryApplicationService.LearningCenterTopic(
                2,
                "chapter-1",
                List.of(concept),
                1,
                1.0,
                55.0,
                statusCounts,
                "computer-network",
                1,
                1.0,
                "topic-1",
                "综合",
                0,
                "2026-05-16T02:00:00Z",
                1,
                1
        );
        MasteryApplicationService.LearningCenterChapter chapter = new MasteryApplicationService.LearningCenterChapter(
                2,
                "chapter-1",
                "综合",
                1,
                1.0,
                55.0,
                statusCounts,
                "computer-network",
                1,
                1.0,
                List.of(topic),
                0,
                "2026-05-16T02:00:00Z",
                1,
                1
        );
        return new MasteryApplicationService.LearningCenterSubject(
                2,
                List.of(chapter),
                1,
                1.0,
                55.0,
                statusCounts,
                "computer-network",
                "computer-network",
                1,
                1.0,
                0,
                "2026-05-16T02:00:00Z",
                1,
                1
        );
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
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
