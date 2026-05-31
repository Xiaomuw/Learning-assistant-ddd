package com.learningassistant.practice.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.practice.domain.PracticeAttempt;
import com.learningassistant.practice.domain.PracticeAttemptRepository;
import com.learningassistant.practice.domain.PracticePack;
import com.learningassistant.practice.domain.PracticePackRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PracticeApplicationServiceTest {
    private InMemoryPracticePackRepository packRepository;
    private InMemoryPracticeAttemptRepository attemptRepository;
    private RecordingLearningEventPublisher learningEventPublisher;
    private RecordingMasteryEvaluationRequester masteryEvaluationRequester;
    private PracticeApplicationService service;

    @BeforeEach
    void setUp() {
        packRepository = new InMemoryPracticePackRepository();
        attemptRepository = new InMemoryPracticeAttemptRepository();
        learningEventPublisher = new RecordingLearningEventPublisher();
        masteryEvaluationRequester = new RecordingMasteryEvaluationRequester();
        service = new PracticeApplicationService(
                packRepository,
                attemptRepository,
                learningEventPublisher,
                masteryEvaluationRequester
        );
    }

    @Test
    void createPackPersistsItemsAndLatestQuizReadsIt() {
        var pack = service.createPack(
                "u1",
                "u1",
                "s1",
                "computer-network",
                "HTTP 练习",
                Map.of("question_id", "q-current"),
                List.of(Map.of("question_id", "q-old")),
                Map.of("source", "h5", "mode", "adaptive"),
                "client-pack-1"
        );

        assertThat(pack.subjectId()).isEqualTo("computer-network");
        assertThat(pack.items()).hasSize(4);
        assertThat(pack.quizRequest()).containsEntry("action", "generate_practice_pack");
        assertThat(pack.quizRequest()).containsEntry("notebook_id", "computer-network");
        assertThat(pack.items().getFirst()).containsEntry("notebook_id", "computer-network");
        assertThat((Map<String, Object>) pack.quizRequest().get("current_practice_question"))
                .containsEntry("question_id", "q-current");
        var lastPracticePack = (List<Map<String, Object>>) pack.quizRequest().get("last_practice_pack");
        assertThat(lastPracticePack).hasSize(1);
        assertThat(lastPracticePack.get(0)).containsEntry("question_id", "q-old");
        assertThat((Map<String, Object>) pack.quizRequest().get("context"))
                .containsEntry("source", "h5")
                .containsEntry("mode", "adaptive");

        var latest = service.latestQuiz("u1", "u1");
        assertThat(latest.sessionId()).isEqualTo("s1");
        assertThat(latest.subjectId()).isEqualTo("computer-network");
        assertThat(latest.quizItems()).hasSize(4);
    }

    @Test
    void latestQuizCanBeScopedBySubjectId() {
        service.createPack("u1", "u1", "s-cn", "computer-network", "HTTP 练习", Map.of(), List.of(), Map.of(), null);
        service.createPack("u1", "u1", "s-ds", "data-structure", "栈练习", Map.of(), List.of(), Map.of(), null);

        var globalLatest = service.latestQuiz("u1", "u1");
        var scopedLatest = service.latestQuiz("u1", "u1", "computer-network");
        var emptyScoped = service.latestQuiz("u1", "u1", "operating-system");

        assertThat(globalLatest.sessionId()).isEqualTo("s-ds");
        assertThat(globalLatest.subjectId()).isEqualTo("data-structure");
        assertThat(scopedLatest.sessionId()).isEqualTo("s-cn");
        assertThat(scopedLatest.subjectId()).isEqualTo("computer-network");
        assertThat(scopedLatest.quizItems()).hasSize(4);
        assertThat(emptyScoped.sessionId()).isEmpty();
        assertThat(emptyScoped.subjectId()).isEqualTo("operating-system");
        assertThat(emptyScoped.quizItems()).isEmpty();
    }

    @Test
    void duplicateClientRequestIdReturnsExistingPack() {
        var first = service.createPack("u1", "u1", "s1", "data-structure", "栈和队列", Map.of(), List.of(), Map.of(), "client-pack-1");
        var duplicate = service.createPack("u1", "u1", "s2", "computer-network", "HTTP", Map.of(), List.of(), Map.of(), "client-pack-1");

        assertThat(duplicate.items()).isEqualTo(first.items());
        assertThat(packRepository.packs).hasSize(1);
    }

    @Test
    void persistGeneratedPackStoresAiItemsAndIsIdempotent() {
        Map<String, Object> generatedItem = quizItem("ai-q1", "b");
        generatedItem.put("options", List.of(
                Map.of("key", "a", "text", "应用层"),
                Map.of("key", "b", "text", "传输层"),
                Map.of("key", "c", "text", "网络层"),
                Map.of("key", "d", "text", "数据链路层")
        ));
        generatedItem.put("source_type", "legacy_graph");
        generatedItem.put("source_name", "LegacyQuestionGraph");
        generatedItem.put("subject_id", "legacy-subject");
        generatedItem.put("notebook_id", "legacy-notebook");
        List<Map<String, Object>> aiItems = List.of(generatedItem);

        var first = service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:job-1",
                Map.of(
                        "action", "GENERATE_PRACTICE_PACK",
                        "intent", "QUIZ_GENERATION",
                        "source", "EXPLICIT_USER_INPUT",
                        "question_type", "SINGLE_CHOICE",
                        "difficulty", "ADAPTIVE",
                        "target_module", "PRACTICE",
                        "count", 1,
                        "subject_id", "wrong-subject",
                        "notebook_id", "wrong-notebook"
                ),
                aiItems,
                Map.of(
                        "runtime", "QuestionGenerationGraph",
                        "status", "DEGRADED",
                        "metrics", "not-an-object",
                        "tool_invocation_trace", Map.of(
                                1, "numeric-key",
                                "didUseWebSearch", "false"
                        )
                ),
                List.of(),
                "AI Worker 已生成题包。"
        );
        var duplicate = service.persistGeneratedPack(
                "u1",
                "u1",
                "s-other",
                "data-structure",
                "栈",
                "ai-task:job-1",
                Map.of(),
                List.of(quizItem("ai-q2", "B")),
                Map.of(),
                List.of(),
                ""
        );

        assertThat(first.subjectId()).isEqualTo("computer-network");
        assertThat(first.items()).hasSize(1);
        assertThat(first.items().getFirst()).containsEntry("source_type", "ai_worker");
        assertThat(first.items().getFirst()).containsEntry("source_name", "QuestionGenerationGraph");
        assertThat(first.items().getFirst())
                .containsEntry("correct_option", Contracts.QuizOptionKeys.B)
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network");
        assertThat((List<Map<String, Object>>) first.items().getFirst().get("options"))
                .extracting(item -> item.get("key"))
                .containsExactly(
                        Contracts.QuizOptionKeys.A,
                        Contracts.QuizOptionKeys.B,
                        Contracts.QuizOptionKeys.C,
                        Contracts.QuizOptionKeys.D
                );
        assertThat(first.quizRequest())
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network")
                .containsEntry("count", 1)
                .containsEntry("action", Contracts.QuizRequestActions.GENERATE_PRACTICE_PACK)
                .containsEntry("intent", Contracts.QuizRequestIntents.QUIZ_GENERATION)
                .containsEntry("source", Contracts.QuizRequestSources.EXPLICIT_USER_INPUT)
                .containsEntry("question_type", Contracts.QuizQuestionTypes.SINGLE_CHOICE)
                .containsEntry("difficulty", Contracts.QuizDifficulties.ADAPTIVE)
                .containsEntry("target_module", Contracts.QuizTargetModules.PRACTICE);
        assertThat(first.generationStatus())
                .containsEntry("runtime", "QuestionGenerationGraph")
                .containsEntry("status", Contracts.PracticeGenerationStatuses.DEGRADED);
        assertThat((Map<String, Object>) first.generationStatus().get("metrics")).isEmpty();
        assertThat((Map<String, Object>) first.generationStatus().get("tool_invocation_trace"))
                .containsEntry("1", "numeric-key")
                .containsEntry("didUseWebSearch", "false");
        assertThat(first.message()).isEqualTo("AI Worker 已生成题包。");
        assertThat(duplicate.items()).isEqualTo(first.items());
        assertThat(packRepository.packs).hasSize(1);
    }

    @Test
    void persistGeneratedPackRejectsNonContractGeneratedQuizOptionKeys() {
        Map<String, Object> invalidCorrectOption = quizItem("ai-invalid-correct", "E");
        Map<String, Object> invalidOptionKey = quizItem("ai-invalid-option", "A");
        invalidOptionKey.put("options", List.of(Map.of("key", "AA", "text", "非法选项")));
        Map<String, Object> incompleteOptions = quizItem("ai-incomplete-options", "A");
        incompleteOptions.put("options", List.of(
                Map.of("key", "A", "text", "应用层"),
                Map.of("key", "B", "text", "传输层")
        ));
        Map<String, Object> blankOptionText = quizItem("ai-blank-option-text", "A");
        blankOptionText.put("options", List.of(
                Map.of("key", "A", "text", ""),
                Map.of("key", "B", "text", "传输层"),
                Map.of("key", "C", "text", "网络层"),
                Map.of("key", "D", "text", "数据链路层")
        ));

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:invalid-correct",
                Map.of(),
                List.of(invalidCorrectOption),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("correct_option 必须是 A/B/C/D");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:invalid-option",
                Map.of(),
                List.of(invalidOptionKey),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("options.key 必须是 A/B/C/D");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:incomplete-options",
                Map.of(),
                List.of(incompleteOptions),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("options 必须完整且唯一包含 A/B/C/D");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:blank-option-text",
                Map.of(),
                List.of(blankOptionText),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("options.text 不能为空");
    }

    @Test
    void persistGeneratedPackRejectsMalformedGeneratedQuizItemsWithoutPartialPersistence() {
        List<Map<String, Object>> nullItemWithValidFollower = new ArrayList<>();
        nullItemWithValidFollower.add(null);
        nullItemWithValidFollower.add(quizItem("ai-valid-after-null", "A"));
        Map<String, Object> blankQuestion = quizItem("ai-blank-question", "A");
        blankQuestion.put("question", " ");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:null-item",
                Map.of(),
                nullItemWithValidFollower,
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("items[0] 不能为空");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:empty-item",
                Map.of(),
                List.of(new LinkedHashMap<>()),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("items[0] 不能为空");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:blank-question",
                Map.of(),
                List.of(blankQuestion, quizItem("ai-valid-after-blank", "A")),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("quiz_item.question 不能为空");

        assertThat(packRepository.packs).isEmpty();
    }

    @Test
    void persistGeneratedPackRejectsMalformedGeneratedQuizOptionsWithoutPartialPersistence() {
        Map<String, Object> nullOptionWithCompleteFollowers = quizItem("ai-null-option", "A");
        List<Object> optionsWithNull = new ArrayList<>();
        optionsWithNull.add(Map.of("key", "A", "text", "应用层"));
        optionsWithNull.add(null);
        optionsWithNull.add(Map.of("key", "B", "text", "传输层"));
        optionsWithNull.add(Map.of("key", "C", "text", "网络层"));
        optionsWithNull.add(Map.of("key", "D", "text", "数据链路层"));
        nullOptionWithCompleteFollowers.put("options", optionsWithNull);

        Map<String, Object> emptyOptionWithCompleteFollowers = quizItem("ai-empty-option", "A");
        emptyOptionWithCompleteFollowers.put("options", List.of(
                Map.of("key", "A", "text", "应用层"),
                new LinkedHashMap<>(),
                Map.of("key", "B", "text", "传输层"),
                Map.of("key", "C", "text", "网络层"),
                Map.of("key", "D", "text", "数据链路层")
        ));

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:null-option",
                Map.of(),
                List.of(nullOptionWithCompleteFollowers),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("options[1] 不能为空");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:empty-option",
                Map.of(),
                List.of(emptyOptionWithCompleteFollowers),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("options[1] 不能为空");

        assertThat(packRepository.packs).isEmpty();
    }

    @Test
    void persistGeneratedPackRejectsNonContractGenerationStatus() {
        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:invalid-status",
                Map.of(),
                List.of(quizItem("ai-q1", "A")),
                Map.of("status", "queued", "runtime", "QuestionGenerationGraph"),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("generation_status.status 必须是 completed/failed/degraded/needs_clarification");
    }

    @Test
    void persistGeneratedPackRejectsNonContractQuizRequestEnums() {
        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:invalid-quiz-request",
                Map.of("action", "make_quiz"),
                List.of(quizItem("ai-q1", "A")),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("quiz_request.action 必须是 OpenAPI 枚举值");
    }

    @Test
    void persistGeneratedPackRejectsNonContractQuizRequestCount() {
        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:zero-count",
                Map.of("count", 0),
                List.of(quizItem("ai-q-zero-count", "A")),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("quiz_request.count 必须是 1 到 10 的整数");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:too-many-count",
                Map.of("count", 11),
                List.of(quizItem("ai-q-too-many-count", "A")),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("quiz_request.count 必须是 1 到 10 的整数");

        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u1",
                "u1",
                "s-ai",
                "computer-network",
                "HTTP 出题",
                "ai-task:fractional-count",
                Map.of("count", 1.5),
                List.of(quizItem("ai-q-fractional-count", "A")),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("quiz_request.count 必须是 1 到 10 的整数");

        assertThat(packRepository.packs).isEmpty();
    }

    @Test
    void recommendationsUseLatestSubjectPackOrFallback() {
        service.createPack("u1", "u1", "s1", "computer-network", "HTTP 练习", Map.of(), List.of(), Map.of(), null);

        var recommendations = service.recommendations("u1", "u1", "computer-network", 2);
        var fallback = service.recommendations("u1", "u1", "data-structure", 3);

        assertThat(recommendations.items()).hasSize(2);
        assertThat(recommendations.subjectId()).isEqualTo("computer-network");
        assertThat(fallback.items()).hasSize(3);
        assertThat(fallback.subjectId()).isEqualTo("data-structure");
    }

    @Test
    void submitAttemptRejectsNonContractSelectedOption() {
        Map<String, Object> quiz = quizItem("q-invalid", "A");

        assertThatThrownBy(() -> service.submitAttempt("u1", "u1", "s1", "data-structure", quiz, "AA", null))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("selected_option 必须是 A/B/C/D");
    }

    @Test
    void submitAttemptScoresAndDuplicateSubmissionIsIdempotent() {
        Map<String, Object> quiz = quizItem("q1", "A");

        var first = service.submitAttempt("u1", "u1", "s1", "data-structure", quiz, "B", null);
        var duplicate = service.submitAttempt("u1", "u1", "s1", "data-structure", quiz, "B", null);

        assertThat(first.correct()).isFalse();
        assertThat(first.correctOption()).isEqualTo("A");
        assertThat(first.analysisStatus()).isEqualTo(Contracts.PracticeAttemptAnalysisStatuses.QUEUED);
        assertThat(duplicate.analysisStatus()).isEqualTo(Contracts.PracticeAttemptAnalysisStatuses.DUPLICATE);
        assertThat(attemptRepository.attempts).hasSize(1);
        assertThat(learningEventPublisher.attempts).hasSize(1);
        assertThat(learningEventPublisher.attempts.getFirst().id()).isEqualTo(attemptRepository.attempts.values().iterator().next().id());
        assertThat(masteryEvaluationRequester.attempts).hasSize(1);
        assertThat(masteryEvaluationRequester.attempts.getFirst().id()).isEqualTo(attemptRepository.attempts.values().iterator().next().id());
    }

    @Test
    void submitAttemptDoesNotFailWhenLearningSideEffectsFail() {
        learningEventPublisher.failNext();
        masteryEvaluationRequester.failNext();
        Map<String, Object> quiz = quizItem("q-side-effect", "A");

        var response = service.submitAttempt("u1", "u1", "s1", "data-structure", quiz, "A", "client-attempt-1");
        var duplicate = service.submitAttempt("u1", "u1", "s1", "data-structure", quiz, "A", "client-attempt-1");

        assertThat(response.correct()).isTrue();
        assertThat(response.analysisStatus()).isEqualTo(Contracts.PracticeAttemptAnalysisStatuses.QUEUED);
        assertThat(duplicate.analysisStatus()).isEqualTo(Contracts.PracticeAttemptAnalysisStatuses.DUPLICATE);
        assertThat(attemptRepository.attempts).hasSize(1);
    }

    @Test
    void rejectsMismatchedAuthenticatedUser() {
        assertThatThrownBy(() -> service.recommendations("u2", "u1", "data-structure", 4))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThatThrownBy(() -> service.latestQuiz("u2", "u1", "data-structure"))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThatThrownBy(() -> service.createPack(
                "u2",
                "u1",
                "s-mismatch",
                "data-structure",
                "跨用户题包必须被拒绝",
                Map.of(),
                List.of(),
                Map.of(),
                "client-pack-mismatch"
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThatThrownBy(() -> service.persistGeneratedPack(
                "u2",
                "u1",
                "s-mismatch",
                "data-structure",
                "跨用户 AI 题包必须被拒绝",
                "ai-task:mismatch",
                Map.of(),
                List.of(quizItem("ai-q-mismatch", "A")),
                Map.of(),
                List.of(),
                ""
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThatThrownBy(() -> service.submitAttempt(
                "u2",
                "u1",
                "s-mismatch",
                "data-structure",
                quizItem("q-mismatch", "A"),
                "A",
                "client-attempt-mismatch"
        ))
                .isInstanceOf(PracticeApplicationException.class)
                .hasMessageContaining("不能访问其他用户");
        assertThat(packRepository.packs).isEmpty();
        assertThat(attemptRepository.attempts).isEmpty();
    }

    private Map<String, Object> quizItem(String questionId, String correctOption) {
        Map<String, Object> quiz = new LinkedHashMap<>();
        quiz.put("question_id", questionId);
        quiz.put("question", "HTTP 属于哪一层协议？");
        quiz.put("correct_option", correctOption);
        quiz.put("options", List.of(
                Map.of("key", "A", "text", "应用层"),
                Map.of("key", "B", "text", "传输层"),
                Map.of("key", "C", "text", "网络层"),
                Map.of("key", "D", "text", "数据链路层")
        ));
        quiz.put("explanation", "HTTP 是应用层协议。");
        quiz.put("knowledge_point", "HTTP");
        quiz.put("option_rationales", Map.of("A", "应用层", "B", "传输层"));
        return quiz;
    }

    private static final class InMemoryPracticePackRepository implements PracticePackRepository {
        private final Map<String, PracticePack> packs = new LinkedHashMap<>();

        @Override
        public PracticePack save(PracticePack pack) {
            PracticePack saved = new PracticePack(
                    pack.id(),
                    pack.userId(),
                    pack.sessionId(),
                    pack.subjectId(),
                    pack.requestText(),
                    pack.clientRequestId(),
                    pack.quizRequest(),
                    pack.items(),
                    pack.generationStatus(),
                    pack.errors(),
                    pack.message(),
                    pack.createdAt() == null ? Instant.now() : pack.createdAt(),
                    Instant.now()
            );
            packs.put(saved.id(), saved);
            return saved;
        }

        @Override
        public Optional<PracticePack> findByUserIdAndClientRequestId(String userId, String clientRequestId) {
            return packs.values().stream()
                    .filter(pack -> pack.userId().equals(userId))
                    .filter(pack -> clientRequestId.equals(pack.clientRequestId()))
                    .findFirst();
        }

        @Override
        public Optional<PracticePack> findLatestByUserId(String userId) {
            return packs.values().stream()
                    .filter(pack -> pack.userId().equals(userId))
                    .reduce((first, second) -> second);
        }

        @Override
        public Optional<PracticePack> findLatestByUserIdAndSubjectId(String userId, String subjectId) {
            return packs.values().stream()
                    .filter(pack -> pack.userId().equals(userId))
                    .filter(pack -> pack.subjectId().equals(subjectId))
                    .reduce((first, second) -> second);
        }
    }

    private static final class InMemoryPracticeAttemptRepository implements PracticeAttemptRepository {
        private final Map<String, PracticeAttempt> attempts = new LinkedHashMap<>();

        @Override
        public PracticeAttempt save(PracticeAttempt attempt) {
            PracticeAttempt saved = new PracticeAttempt(
                    attempt.id(),
                    attempt.userId(),
                    attempt.sessionId(),
                    attempt.subjectId(),
                    attempt.questionId(),
                    attempt.questionSnapshot(),
                    attempt.selectedOption(),
                    attempt.correctOption(),
                    attempt.correct(),
                    attempt.result(),
                    attempt.idempotencyKey(),
                    attempt.createdAt() == null ? Instant.now() : attempt.createdAt()
            );
            attempts.put(saved.id(), saved);
            return saved;
        }

        @Override
        public Optional<PracticeAttempt> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey) {
            return attempts.values().stream()
                    .filter(attempt -> attempt.userId().equals(userId))
                    .filter(attempt -> attempt.idempotencyKey().equals(idempotencyKey))
                    .findFirst();
        }
    }

    private static final class RecordingLearningEventPublisher implements LearningEventPublisher {
        private final List<PracticeAttempt> attempts = new ArrayList<>();
        private boolean failNext;

        @Override
        public void publishPracticeAttempt(PracticeAttempt attempt) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("learning event unavailable");
            }
            attempts.add(attempt);
        }

        void failNext() {
            failNext = true;
        }
    }

    private static final class RecordingMasteryEvaluationRequester implements MasteryEvaluationRequester {
        private final List<PracticeAttempt> attempts = new ArrayList<>();
        private boolean failNext;

        @Override
        public void requestPracticeAttemptEvaluation(PracticeAttempt attempt) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("mastery evaluation unavailable");
            }
            attempts.add(attempt);
        }

        void failNext() {
            failNext = true;
        }
    }
}
