package com.learningassistant.mastery.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.mastery.domain.LearningEvent;
import com.learningassistant.mastery.domain.LearningEventRepository;
import com.learningassistant.mastery.domain.MasterySnapshot;
import com.learningassistant.mastery.domain.MasterySnapshotRepository;
import com.learningassistant.mastery.domain.UserMemory;
import com.learningassistant.mastery.domain.UserMemoryRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MasteryApplicationServiceTest {
    private InMemoryLearningEventRepository eventRepository;
    private InMemoryUserMemoryRepository memoryRepository;
    private InMemoryMasterySnapshotRepository snapshotRepository;
    private RecordingMasteryEvaluationRequester masteryEvaluationRequester;
    private MasteryApplicationService service;

    @BeforeEach
    void setUp() {
        eventRepository = new InMemoryLearningEventRepository();
        memoryRepository = new InMemoryUserMemoryRepository();
        snapshotRepository = new InMemoryMasterySnapshotRepository();
        masteryEvaluationRequester = new RecordingMasteryEvaluationRequester();
        service = new MasteryApplicationService(
                eventRepository,
                memoryRepository,
                snapshotRepository,
                masteryEvaluationRequester,
                Clock.fixed(Instant.parse("2026-05-16T00:00:00Z"), ZoneOffset.UTC)
        );
    }

    @Test
    void appendExposureProjectsKnowledgeMasteryAndMemory() {
        var result = service.appendEvents(List.of(event(
                "event-1",
                "qa.exposure",
                "u1",
                Map.of(
                        "subject_id", "data-structure",
                        "knowledge_point", "HashMap",
                        "session_id", "s1"
                )
        )));

        assertThat(result.inserted()).isEqualTo(1);
        var mastery = service.knowledgeMastery("u1", "u1", "data-structure", 10);
        assertThat(mastery.items()).hasSize(1);
        assertThat(mastery.items().getFirst().knowledgePoint()).isEqualTo("HashMap");
        assertThat(mastery.items().getFirst().exposureCount()).isEqualTo(1);

        var memory = service.memory("u1", "u1");
        assertThat(memory.recentTopics()).containsExactly("HashMap");
        assertThat(memory.lastSession()).isEqualTo("s1");
    }

    @Test
    void appendEventsCanonicalizesEventTypeAliasesAtFactBoundary() {
        service.appendEvents(List.of(
                event(
                        "event-1",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列")
                ),
                event(
                        "event-2",
                        "practice-attempt",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈", "is_correct", true)
                ),
                event(
                        "event-3",
                        "masteryUpdated",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "树")
                )
        ));

        assertThat(eventRepository.events.values())
                .extracting(LearningEvent::eventType)
                .containsExactly(
                        Contracts.LearningEventTypes.EVIDENCE_USED,
                        Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
                        Contracts.LearningEventTypes.MASTERY_UPDATED
                );
    }

    @Test
    void appendEventsSkipsNonContractEventTypesAtFactBoundary() {
        var result = service.appendEvents(List.of(
                event(
                        "event-invalid",
                        "custom.experimental.event",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列")
                ),
                event(
                        "event-valid",
                        "question.answered",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈")
                )
        ));

        assertThat(result.accepted()).isEqualTo(1);
        assertThat(result.inserted()).isEqualTo(1);
        assertThat(eventRepository.events.values())
                .extracting(LearningEvent::eventType)
                .containsExactly(Contracts.LearningEventTypes.QUESTION_ANSWERED);
        assertThat(service.knowledgeMastery("u1", "u1", "data-structure", 10).items())
                .extracting(MasteryApplicationService.KnowledgeMasteryItem::knowledgePoint)
                .containsExactly("栈");
    }

    @Test
    void wrongAttemptUpdatesWeakPointsErrorsAndLearningCenter() {
        service.appendEvents(List.of(event(
                "event-1",
                "practice.attempt",
                "u1",
                Map.of(
                        "subject_id", "computer-network",
                        "knowledge_point", "HTTP",
                        "concept_id", "cn-http",
                        "concept_name", "HTTP 协议",
                        "is_correct", false,
                        "weak_points", List.of("状态码")
                )
        )));

        var mastery = service.knowledgeMastery("u1", "u1", "computer-network", 10);
        assertThat(mastery.subjectId()).isEqualTo("computer-network");
        assertThat(mastery.items().getFirst().attemptCount()).isEqualTo(1);
        assertThat(mastery.items().getFirst().wrongCount()).isEqualTo(1);
        assertThat(mastery.items().getFirst().masteryLevel()).isEqualTo(Contracts.KnowledgeMasteryLevels.WEAK);

        var memory = service.memory("u1", "u1");
        assertThat(memory.weakPoints()).containsExactly("状态码", "HTTP");
        assertThat(memory.errorCount()).containsEntry("HTTP", 1);

        var learningCenter = service.learningCenter("u1", "u1", "computer-network");
        assertThat(learningCenter.factsSource()).isEqualTo(Contracts.LearningCenterFactSources.GRAPH);
        assertThat(learningCenter.generatedAt()).isEqualTo("2026-05-16T00:00:00Z");
        assertThat(learningCenter.subjects()).hasSize(1);
        assertThat(learningCenter.nextMove().conceptId()).isEqualTo("cn-http");
        assertThat(learningCenter.nextMove().recommendedAction()).isEqualTo("review_weak");
        assertThat(learningCenter.subjects().getFirst().statusCounts().weak()).isEqualTo(1);
    }

    @Test
    void learningCenterAggregateCountsTestedAndUntestedConceptSnapshots() {
        service.appendEvents(List.of(
                event(
                        "event-exposure-only",
                        "qa.exposure",
                        "u1",
                        Map.of(
                                "subject_id", "computer-network",
                                "knowledge_point", "DNS",
                                "concept_id", "cn-dns"
                        )
                ),
                event(
                        "event-correct-attempt",
                        "practice.attempt",
                        "u1",
                        Map.of(
                                "subject_id", "computer-network",
                                "knowledge_point", "TCP",
                                "concept_id", "cn-tcp",
                                "is_correct", true,
                                "mastery_score", 0.9
                        )
                ),
                event(
                        "event-wrong-attempt",
                        "practice.attempt",
                        "u1",
                        Map.of(
                                "subject_id", "computer-network",
                                "knowledge_point", "UDP",
                                "concept_id", "cn-udp",
                                "is_correct", false
                        )
                )
        ));

        var learningCenter = service.learningCenter("u1", "u1", "computer-network");
        var subject = learningCenter.subjects().getFirst();
        var chapter = subject.chapters().getFirst();
        var topic = chapter.topics().getFirst();

        assertThat(subject.testedCount()).isEqualTo(2);
        assertThat(subject.untestedCount()).isEqualTo(1);
        assertThat(subject.testedRatio()).isEqualTo(2.0 / 3.0);
        assertThat(subject.attemptCount()).isEqualTo(2);
        assertThat(subject.correctCount()).isEqualTo(1);
        assertThat(subject.wrongCount()).isEqualTo(1);
        assertThat(subject.statusCounts().mastered()).isEqualTo(1);
        assertThat(subject.statusCounts().weak()).isEqualTo(2);
        assertThat(chapter.testedCount()).isEqualTo(2);
        assertThat(chapter.untestedCount()).isEqualTo(1);
        assertThat(topic.testedCount()).isEqualTo(2);
        assertThat(topic.untestedCount()).isEqualTo(1);
    }

    @Test
    void knowledgeMasteryDoesNotLeakNonContractMasteryLevel() {
        snapshotRepository.save(new MasterySnapshot(
                "snapshot-drift",
                "u1",
                "computer-network",
                "HTTP",
                "",
                "",
                "",
                "",
                "",
                1,
                1,
                0,
                1,
                30.0,
                "experimental",
                Instant.parse("2026-05-16T00:00:00Z"),
                Instant.parse("2026-05-16T00:00:00Z"),
                Instant.parse("2026-05-16T00:00:00Z")
        ));

        var mastery = service.knowledgeMastery("u1", "u1", "computer-network", 10);

        assertThat(mastery.items().getFirst().masteryLevel()).isEqualTo(Contracts.KnowledgeMasteryLevels.WEAK);
    }

    @Test
    void learningCenterDoesNotLeakNonContractMasteryStatus() {
        snapshotRepository.save(new MasterySnapshot(
                "snapshot-drift-learning-center",
                "u1",
                "computer-network",
                "HTTP",
                "chapter-http",
                "topic-http",
                "concept-http",
                "HTTP",
                "",
                1,
                1,
                0,
                1,
                30.0,
                "experimental",
                Instant.parse("2026-05-16T00:00:00Z"),
                Instant.parse("2026-05-16T00:00:00Z"),
                Instant.parse("2026-05-16T00:00:00Z")
        ));

        var learningCenter = service.learningCenter("u1", "u1", "computer-network");
        var concept = learningCenter.subjects().getFirst().chapters().getFirst().topics().getFirst().concepts().getFirst();

        assertThat(concept.status()).isEqualTo(Contracts.LearningCenterStatuses.WEAK);
        assertThat(concept.statusCounts().weak()).isEqualTo(1);
        assertThat(learningCenter.nextMove().status()).isEqualTo(Contracts.LearningCenterStatuses.WEAK);
        assertThat(learningCenter.nextMove().recommendedAction())
                .isEqualTo(Contracts.LearningCenterNextMoveRecommendedActions.REVIEW_WEAK);
    }

    @Test
    void duplicateEventIsIdempotent() {
        var command = event(
                "event-1",
                "practice.attempt",
                "u1",
                Map.of("subject_id", "data-structure", "knowledge_point", "栈", "is_correct", false)
        );

        var first = service.appendEvents(List.of(command));
        var duplicate = service.appendEvents(List.of(command));

        assertThat(first.inserted()).isEqualTo(1);
        assertThat(duplicate.duplicates()).isEqualTo(1);
        var item = service.knowledgeMastery("u1", "u1", "data-structure", 10).items().getFirst();
        assertThat(item.attemptCount()).isEqualTo(1);
        assertThat(service.memory("u1", "u1").errorCount()).containsEntry("栈", 1);
    }

    @Test
    void appendAttemptNormalizesBooleanLikeCorrectnessPayloads() {
        service.appendEvents(List.of(
                event(
                        "event-1",
                        "practice.attempt",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "树", "is_correct", "1")
                ),
                event(
                        "event-2",
                        "practice.attempt",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "图", "correct", 0)
                )
        ));

        var items = service.knowledgeMastery("u1", "u1", "data-structure", 10).items();
        var tree = items.stream().filter(item -> item.knowledgePoint().equals("树")).findFirst().orElseThrow();
        var graph = items.stream().filter(item -> item.knowledgePoint().equals("图")).findFirst().orElseThrow();

        assertThat(tree.correctCount()).isEqualTo(1);
        assertThat(tree.wrongCount()).isZero();
        assertThat(graph.correctCount()).isZero();
        assertThat(graph.wrongCount()).isEqualTo(1);
        assertThat(service.memory("u1", "u1").weakPoints()).containsExactly("图");
    }

    @Test
    void hashKeyDuplicateIsIdempotentAcrossDifferentEventIds() {
        var first = new MasteryApplicationService.LearningEventCommand(
                "event-1",
                "qa.exposure",
                "u1",
                "data-structure",
                null,
                "run-1",
                "same-hash",
                Map.of("knowledge_point", "队列")
        );
        var duplicate = new MasteryApplicationService.LearningEventCommand(
                "event-2",
                "qa.exposure",
                "u1",
                "data-structure",
                null,
                "run-2",
                "same-hash",
                Map.of("knowledge_point", "队列")
        );

        service.appendEvents(List.of(first));
        var result = service.appendEvents(List.of(duplicate));

        assertThat(result.duplicates()).isEqualTo(1);
        assertThat(service.knowledgeMastery("u1", "u1", "data-structure", 10).items().getFirst().exposureCount()).isEqualTo(1);
    }

    @Test
    void masteryUpdatedEventProjectsGraphScoreWithoutInflatingAttemptOrExposureCounts() {
        service.appendEvents(List.of(event(
                "attempt-1",
                "practice.attempt",
                "u1",
                Map.of(
                        "subject_id", "data-structure",
                        "knowledge_point", "栈",
                        "is_correct", false
                )
        )));
        service.appendEvents(List.of(event(
                "mastery-1",
                "mastery.updated",
                "u1",
                Map.of(
                        "subject_id", "data-structure",
                        "knowledge_point", "栈",
                        "concept_id", "ds-stack",
                        "concept_name", "栈结构",
                        "p_mastery", 0.72,
                        "session_id", "s1"
                )
        )));

        var mastery = service.knowledgeMastery("u1", "u1", "data-structure", 10);
        var item = mastery.items().getFirst();

        assertThat(item.knowledgePoint()).isEqualTo("栈");
        assertThat(item.conceptId()).isEqualTo("ds-stack");
        assertThat(item.conceptName()).isEqualTo("栈结构");
        assertThat(item.exposureCount()).isZero();
        assertThat(item.attemptCount()).isEqualTo(1);
        assertThat(item.wrongCount()).isEqualTo(1);
        assertThat(item.masteryScore()).isEqualTo(72.0);
        assertThat(item.masteryLevel()).isEqualTo(Contracts.KnowledgeMasteryLevels.LEARNING);

        var learningCenter = service.learningCenter("u1", "u1", "data-structure");
        assertThat(learningCenter.nextMove().conceptId()).isEqualTo("ds-stack");
        assertThat(learningCenter.nextMove().status()).isEqualTo(Contracts.LearningCenterStatuses.LEARNING);
        assertThat(learningCenter.subjects().getFirst().statusCounts().learning()).isEqualTo(1);
    }

    @Test
    void pendingExposureEventsTriggerBatchedMasteryEvaluationOnce() {
        service.appendEvents(List.of(
                event(
                        "event-1",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
                ),
                event(
                        "event-2",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈", "session_id", "s1")
                )
        ));

        var first = service.triggerPendingMasteryEvaluations(10);
        var second = service.triggerPendingMasteryEvaluations(10);

        assertThat(first.scannedEvents()).isEqualTo(2);
        assertThat(first.triggeredBatches()).isEqualTo(1);
        assertThat(first.triggeredEvents()).isEqualTo(2);
        assertThat(first.failedBatches()).isZero();
        assertThat(first.consumedEvents()).isEqualTo(2);
        assertThat(masteryEvaluationRequester.batches()).hasSize(1);
        assertThat(masteryEvaluationRequester.batches().getFirst().clientRequestId()).startsWith("scheduled-mastery:");
        assertThat(masteryEvaluationRequester.batches().getFirst().events()).hasSize(2);
        assertThat(second.triggeredBatches()).isZero();
    }

    @Test
    void masteryOutputEventsAreConsumedWithoutRetriggeringScheduledEvaluation() {
        service.appendEvents(List.of(
                event(
                        "event-next-step",
                        "next.step.recommended",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
                ),
                event(
                        "event-mastery-updated",
                        "mastery.updated",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
                )
        ));

        var result = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10);
        var repeated = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10);

        assertThat(result.scannedEvents()).isEqualTo(2);
        assertThat(result.triggeredBatches()).isZero();
        assertThat(result.triggeredEvents()).isZero();
        assertThat(result.failedBatches()).isZero();
        assertThat(result.consumedEvents()).isEqualTo(2);
        assertThat(repeated.scannedEvents()).isZero();
        assertThat(masteryEvaluationRequester.batches()).isEmpty();
    }

    @Test
    void pendingExposureEventsAreSplitByMaxEventsPerEvaluationBatch() {
        service.appendEvents(List.of(
                event(
                        "event-1",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
                ),
                event(
                        "event-2",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈", "session_id", "s1")
                ),
                event(
                        "event-3",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "链表", "session_id", "s1")
                )
        ));

        var result = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10, 2);

        assertThat(result.scannedEvents()).isEqualTo(3);
        assertThat(result.triggeredBatches()).isEqualTo(2);
        assertThat(result.triggeredEvents()).isEqualTo(3);
        assertThat(result.consumedEvents()).isEqualTo(3);
        assertThat(masteryEvaluationRequester.batches()).hasSize(2);
        assertThat(masteryEvaluationRequester.batches().get(0).events()).hasSize(2);
        assertThat(masteryEvaluationRequester.batches().get(1).events()).hasSize(1);
    }

    @Test
    void filteredPendingMasteryEvaluationOnlyConsumesRequestedUserAndSubject() {
        service.appendEvents(List.of(
                event(
                        "event-1",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
                ),
                event(
                        "event-2",
                        "qa.exposure",
                        "u2",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s2")
                ),
                event(
                        "event-3",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "computer-network", "knowledge_point", "HTTP", "session_id", "s3")
                )
        ));

        var filtered = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10);
        var repeated = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10);

        assertThat(filtered.scannedEvents()).isEqualTo(1);
        assertThat(filtered.triggeredBatches()).isEqualTo(1);
        assertThat(filtered.triggeredEvents()).isEqualTo(1);
        assertThat(filtered.consumedEvents()).isEqualTo(1);
        assertThat(repeated.scannedEvents()).isZero();
        assertThat(masteryEvaluationRequester.batches()).hasSize(1);
        assertThat(masteryEvaluationRequester.batches().getFirst().userId()).isEqualTo("u1");
        assertThat(masteryEvaluationRequester.batches().getFirst().subjectId()).isEqualTo("data-structure");

        var remaining = service.triggerPendingMasteryEvaluations(10);

        assertThat(remaining.scannedEvents()).isEqualTo(2);
        assertThat(remaining.triggeredEvents()).isEqualTo(2);
    }

    @Test
    void practiceAttemptAndMasteryEventsAreConsumedWithoutScheduledRetrigger() {
        service.appendEvents(List.of(
                event(
                        "attempt-1",
                        "practice.attempt",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈", "is_correct", false)
                ),
                event(
                        "mastery-1",
                        "mastery.updated",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈")
                )
        ));

        var result = service.triggerPendingMasteryEvaluations(10);

        assertThat(result.scannedEvents()).isEqualTo(2);
        assertThat(result.triggeredBatches()).isZero();
        assertThat(result.consumedEvents()).isEqualTo(2);
        assertThat(masteryEvaluationRequester.batches()).isEmpty();
        assertThat(service.triggerPendingMasteryEvaluations(10).scannedEvents()).isZero();
    }

    @Test
    void failedScheduledTriggerLeavesEventsPendingForRetry() {
        service.appendEvents(List.of(event(
                "event-1",
                "qa.exposure",
                "u1",
                Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
        )));
        masteryEvaluationRequester.failNext = true;

        var failed = service.triggerPendingMasteryEvaluations(10);
        var retried = service.triggerPendingMasteryEvaluations(10);

        assertThat(failed.triggeredBatches()).isZero();
        assertThat(failed.failedBatches()).isEqualTo(1);
        assertThat(failed.consumedEvents()).isZero();
        assertThat(retried.triggeredBatches()).isEqualTo(1);
        assertThat(retried.consumedEvents()).isEqualTo(1);
    }

    @Test
    void failedScheduledBatchKeepsOnlyThatBatchPendingForRetry() {
        service.appendEvents(List.of(
                event(
                        "event-1",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "队列", "session_id", "s1")
                ),
                event(
                        "event-2",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "栈", "session_id", "s1")
                ),
                event(
                        "event-3",
                        "qa.exposure",
                        "u1",
                        Map.of("subject_id", "data-structure", "knowledge_point", "链表", "session_id", "s1")
                )
        ));
        masteryEvaluationRequester.failNext = true;

        var partiallyFailed = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10, 2);
        var retried = service.triggerPendingMasteryEvaluations("u1", "data-structure", 10, 2);

        assertThat(partiallyFailed.scannedEvents()).isEqualTo(3);
        assertThat(partiallyFailed.triggeredBatches()).isEqualTo(1);
        assertThat(partiallyFailed.triggeredEvents()).isEqualTo(1);
        assertThat(partiallyFailed.failedBatches()).isEqualTo(1);
        assertThat(partiallyFailed.consumedEvents()).isEqualTo(1);
        assertThat(retried.scannedEvents()).isEqualTo(2);
        assertThat(retried.triggeredBatches()).isEqualTo(1);
        assertThat(retried.triggeredEvents()).isEqualTo(2);
        assertThat(retried.consumedEvents()).isEqualTo(2);
    }

    @Test
    void rejectsMismatchedAuthenticatedUser() {
        assertThatThrownBy(() -> service.memory("u2", "u1"))
                .isInstanceOf(MasteryApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThatThrownBy(() -> service.knowledgeMastery("u2", "u1", "data-structure", 10))
                .isInstanceOf(MasteryApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThatThrownBy(() -> service.learningCenter("u2", "u1", "data-structure"))
                .isInstanceOf(MasteryApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
    }

    private MasteryApplicationService.LearningEventCommand event(
            String id,
            String type,
            String userId,
            Map<String, Object> payload
    ) {
        return new MasteryApplicationService.LearningEventCommand(
                id,
                type,
                userId,
                null,
                null,
                "",
                "",
                new LinkedHashMap<>(payload)
        );
    }

    private static final class InMemoryLearningEventRepository implements LearningEventRepository {
        private final Map<String, LearningEvent> events = new LinkedHashMap<>();
        private final Map<String, String> hashIndex = new LinkedHashMap<>();

        @Override
        public boolean appendIfAbsent(LearningEvent event) {
            if (events.containsKey(event.id())) {
                return false;
            }
            String hashKey = event.hashKey();
            String hashIndexKey = event.userId() + "\0" + hashKey;
            if (!hashKey.isBlank() && hashIndex.containsKey(hashIndexKey)) {
                return false;
            }
            events.put(event.id(), event);
            if (!hashKey.isBlank()) {
                hashIndex.put(hashIndexKey, event.id());
            }
            return true;
        }

        @Override
        public List<LearningEvent> listPendingMasteryEvaluation(int limit) {
            return listPendingMasteryEvaluation("", "", limit);
        }

        @Override
        public List<LearningEvent> listPendingMasteryEvaluation(String userId, String subjectId, int limit) {
            String normalizedUserId = userId == null ? "" : userId.trim();
            String normalizedSubjectId = subjectId == null ? "" : subjectId.trim();
            return events.values().stream()
                    .filter(event -> event.masteryEvaluationRequestedAt() == null)
                    .filter(event -> normalizedUserId.isBlank() || event.userId().equals(normalizedUserId))
                    .filter(event -> normalizedSubjectId.isBlank() || event.subjectId().equals(normalizedSubjectId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public void markMasteryEvaluationRequested(List<String> eventIds, Instant requestedAt) {
            for (String eventId : eventIds) {
                LearningEvent event = events.get(eventId);
                if (event == null || event.masteryEvaluationRequestedAt() != null) {
                    continue;
                }
                events.put(eventId, new LearningEvent(
                        event.id(),
                        event.eventType(),
                        event.userId(),
                        event.subjectId(),
                        event.knowledgePoint(),
                        event.chapterId(),
                        event.topicId(),
                        event.conceptId(),
                        event.conceptName(),
                        event.graphRunId(),
                        event.hashKey(),
                        event.payload(),
                        event.createdAt(),
                        requestedAt
                ));
            }
        }
    }

    private static final class RecordingMasteryEvaluationRequester implements MasteryEvaluationRequester {
        private final List<MasteryEvaluationBatch> batches = new java.util.ArrayList<>();
        private boolean failNext;

        @Override
        public void requestEvaluation(MasteryEvaluationBatch batch) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("simulated trigger failure");
            }
            batches.add(batch);
        }

        List<MasteryEvaluationBatch> batches() {
            return batches;
        }
    }

    private static final class InMemoryUserMemoryRepository implements UserMemoryRepository {
        private final Map<String, UserMemory> memories = new LinkedHashMap<>();

        @Override
        public Optional<UserMemory> findByUserId(String userId) {
            return Optional.ofNullable(memories.get(userId));
        }

        @Override
        public UserMemory save(UserMemory memory) {
            memories.put(memory.userId(), memory);
            return memory;
        }
    }

    private static final class InMemoryMasterySnapshotRepository implements MasterySnapshotRepository {
        private final Map<String, MasterySnapshot> snapshots = new LinkedHashMap<>();

        @Override
        public Optional<MasterySnapshot> findByKey(String userId, String subjectId, String knowledgePoint) {
            return snapshots.values().stream()
                    .filter(snapshot -> snapshot.userId().equals(userId))
                    .filter(snapshot -> snapshot.subjectId().equals(subjectId))
                    .filter(snapshot -> snapshot.knowledgePoint().equals(knowledgePoint))
                    .findFirst();
        }

        @Override
        public MasterySnapshot save(MasterySnapshot snapshot) {
            snapshots.put(snapshot.id(), snapshot);
            return snapshot;
        }

        @Override
        public List<MasterySnapshot> listByUserId(String userId, String subjectId, int limit) {
            return snapshots.values().stream()
                    .filter(snapshot -> snapshot.userId().equals(userId))
                    .filter(snapshot -> subjectId == null || subjectId.isBlank() || snapshot.subjectId().equals(subjectId))
                    .sorted(Comparator.comparing(MasterySnapshot::masteryScore))
                    .limit(limit)
                    .toList();
        }
    }
}
