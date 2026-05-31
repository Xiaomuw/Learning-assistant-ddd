package com.learningassistant.conversation.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.MasteryLearningEventPublisher;
import com.learningassistant.conversation.application.PracticePackRecorder;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobCreateResult;
import com.learningassistant.conversation.domain.ChatJobRepository;
import com.learningassistant.conversation.domain.ChatJobStatus;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;

class AiResultListenerTest {
    private InMemoryChatJobRepository repository;
    private RecordingMasteryLearningEventPublisher masteryPublisher;
    private RecordingPracticePackRecorder practicePackRecorder;
    private AiResultListener listener;

    @BeforeEach
    void setUp() {
        repository = new InMemoryChatJobRepository();
        masteryPublisher = new RecordingMasteryLearningEventPublisher();
        practicePackRecorder = new RecordingPracticePackRecorder();
        listener = new AiResultListener(repository, masteryPublisher, practicePackRecorder);
    }

    @Test
    void resultWithBlankTaskIdIsRejectedWithoutRequeue() {
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of("final_answer", "blank task id should not be acknowledged"),
                List.of(),
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "   ",
                Map.of()
        );

        assertThatThrownBy(() -> listener.onQaResult(result))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class)
                .hasMessageContaining("task_id must be non-blank");
        assertThat(practicePackRecorder.records()).isEmpty();
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void practiceResultCompletesJobAndRecordsGeneratedPack() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-1",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-1",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Map<String, Object> legacySourceItem = validQuizItemPayload("q1", "A");
        legacySourceItem.put("source_type", "legacy_graph");
        legacySourceItem.put("source_name", "LegacyQuestionGraph");
        legacySourceItem.put("subject_id", "legacy-subject");
        legacySourceItem.put("notebook_id", "legacy-notebook");
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "已生成练习题包。",
                        "quiz_request", Map.of(
                                "action", "generate_practice_pack",
                                "count", 1,
                                "subject_id", "wrong-subject",
                                "notebook_id", "wrong-notebook"
                        )
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(aiQuizItem(legacySourceItem)),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-1",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        assertThat(repository.findByJobId("job-practice-1"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.COMPLETED);
        ChatResponse completedResponse = repository.findByJobId("job-practice-1").orElseThrow().result();
        Map<String, Object> completedItem = completedResponse.quizItems().getFirst();
        assertThat(completedItem)
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network")
                .containsEntry("source_type", "ai_worker")
                .containsEntry("source_name", "QuestionGenerationGraph");
        assertThat(completedResponse.quizRequest())
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network");
        assertThat(practicePackRecorder.records()).hasSize(1);
        assertThat(practicePackRecorder.records().getFirst().job().jobId()).isEqualTo("job-practice-1");
        assertThat(practicePackRecorder.records().getFirst().result().quizItems().getFirst())
                .satisfies(item -> {
                    assertThat(item.subjectId()).isEqualTo("computer-network");
                    assertThat(item.notebookId()).isEqualTo("computer-network");
                    assertThat(item.sourceType()).isEqualTo("ai_worker");
                    assertThat(item.sourceName()).isEqualTo("QuestionGenerationGraph");
                });
        assertThat(practicePackRecorder.records().getFirst().result().finalResponse().get("quiz_request"))
                .isInstanceOfSatisfying(Map.class, quizRequest -> assertThat(quizRequest)
                        .containsEntry("subject_id", "computer-network")
                        .containsEntry("notebook_id", "computer-network"));
    }

    @Test
    void practiceResultDefaultsPublicClassificationFromDurableJobRoute() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-default-route",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-default-route",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "final_answer", "已生成练习题包。",
                        "generation_status", Map.of("status", Contracts.PracticeGenerationStatuses.COMPLETED)
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-default-route",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatResponse response = repository.findByJobId("job-practice-default-route").orElseThrow().result();
        assertThat(response.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION);
        assertThat(response.route()).isEqualTo(Contracts.ChatResponseRoutes.PRACTICE);
        assertThat(response.quizItems()).hasSize(1);
        assertThat(practicePackRecorder.records()).hasSize(1);
    }

    @Test
    void practiceResultCanUseDurableRouteColumnWhenRequestPayloadRouteIsMissing() {
        repository.createIfAbsent(new ChatAsyncJob(
                "job-practice-route-column",
                "u1",
                "s1",
                "s1",
                "client-1",
                "req-practice-route-column",
                "req-practice-route-column",
                ChatJobStatus.PENDING,
                Map.of("question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                "",
                "",
                "",
                "PRACTICE_GENERATION",
                null,
                null,
                Instant.now().plusSeconds(60),
                null,
                null
        ));

        listener.onPracticeResult(practiceResult(
                "job-practice-route-column",
                List.of(validQuizItem("q1", "A"))
        ));

        ChatAsyncJob job = repository.findByJobId("job-practice-route-column").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION);
        assertThat(job.result().route()).isEqualTo(Contracts.ChatResponseRoutes.PRACTICE);
        assertThat(practicePackRecorder.records()).hasSize(1);
    }

    @Test
    void practiceResultCannotCompleteQaJobWithSameTaskId() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-channel-mismatch",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, "client-1"),
                "req-qa-channel-mismatch",
                Map.of("route", "QA_GRAPH", "question", "解释 HTTP", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = practiceResult(
                "job-qa-channel-mismatch",
                List.of(validQuizItem("q1", "A"))
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-channel-mismatch").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_route_mismatch")
                .containsEntry("reason", "ai_result_route_mismatch")
                .containsEntry("retryable", false)
                .containsEntry("result_channel", Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey())
                .containsEntry("job_route", "QA_GRAPH");
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void qaResultCannotCompletePracticeJobWithSameTaskId() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-channel-mismatch",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-channel-mismatch",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", Contracts.ChatResponseQuestionTypes.CONCEPT,
                        "route", Contracts.ChatResponseRoutes.EXPLAIN,
                        "final_answer", "HTTP 是应用层协议。"
                ),
                List.of(Map.of(
                        "id", "event-qa-1",
                        "event_type", "question_answered",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-channel-mismatch",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-channel-mismatch").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_route_mismatch")
                .containsEntry("reason", "ai_result_route_mismatch")
                .containsEntry("retryable", false)
                .containsEntry("result_channel", Contracts.AiTaskChannels.QA_RESULT.routingKey())
                .containsEntry("job_route", "PRACTICE_GENERATION");
        assertThat(practicePackRecorder.records()).isEmpty();
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void masteryResultCannotCompleteQaJobWithSameTaskId() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-mastery-channel-mismatch",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, "client-1"),
                "req-qa-mastery-channel-mismatch",
                Map.of("route", "QA_GRAPH", "question", "解释 HTTP", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = completedResult("job-qa-mastery-channel-mismatch", List.of(Map.of(
                "id", "event-mastery-1",
                "event_type", "mastery_updated",
                "user_id", "u1",
                "concept_id", "HTTP"
        )));

        listener.onMasteryResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-mastery-channel-mismatch").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_route_mismatch")
                .containsEntry("reason", "ai_result_route_mismatch")
                .containsEntry("retryable", false)
                .containsEntry("result_channel", Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey())
                .containsEntry("job_route", "QA_GRAPH");
        assertThat(practicePackRecorder.records()).isEmpty();
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void masteryResultCannotCompletePracticeJobWithSameTaskId() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-mastery-channel-mismatch",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-mastery-channel-mismatch",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = completedResult("job-practice-mastery-channel-mismatch", List.of(Map.of(
                "id", "event-mastery-1",
                "event_type", "mastery_updated",
                "user_id", "u1",
                "concept_id", "HTTP"
        )));

        listener.onMasteryResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-mastery-channel-mismatch").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_route_mismatch")
                .containsEntry("reason", "ai_result_route_mismatch")
                .containsEntry("retryable", false)
                .containsEntry("result_channel", Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey())
                .containsEntry("job_route", "PRACTICE_GENERATION");
        assertThat(practicePackRecorder.records()).isEmpty();
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void qaResultCannotCompleteMasteryJobWithSameTaskId() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-mastery-qa-channel-mismatch",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, "client-1"),
                "req-mastery-qa-channel-mismatch",
                Map.of("route", "MASTERY_EVALUATION", "question", "评估 HTTP 掌握度", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", Contracts.ChatResponseQuestionTypes.CONCEPT,
                        "route", Contracts.ChatResponseRoutes.EXPLAIN,
                        "final_answer", "HTTP 是应用层协议。"
                ),
                List.of(Map.of(
                        "id", "event-qa-1",
                        "event_type", "question_answered",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-mastery-qa-channel-mismatch",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-mastery-qa-channel-mismatch").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_route_mismatch")
                .containsEntry("reason", "ai_result_route_mismatch")
                .containsEntry("retryable", false)
                .containsEntry("result_channel", Contracts.AiTaskChannels.QA_RESULT.routingKey())
                .containsEntry("job_route", "MASTERY_EVALUATION");
        assertThat(practicePackRecorder.records()).isEmpty();
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void practiceResultCannotCompleteMasteryJobWithSameTaskId() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-mastery-practice-channel-mismatch",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, "client-1"),
                "req-mastery-practice-channel-mismatch",
                Map.of("route", "MASTERY_EVALUATION", "question", "评估 HTTP 掌握度", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = practiceResult(
                "job-mastery-practice-channel-mismatch",
                List.of(validQuizItem("q1", "A"))
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-mastery-practice-channel-mismatch").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_route_mismatch")
                .containsEntry("reason", "ai_result_route_mismatch")
                .containsEntry("retryable", false)
                .containsEntry("result_channel", Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey())
                .containsEntry("job_route", "MASTERY_EVALUATION");
        assertThat(practicePackRecorder.records()).isEmpty();
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void practiceResultWithNonContractPublicRouteFailsJobBeforeRecordingGeneratedPack() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-bad-public-route",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-bad-public-route",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice_drift",
                        "final_answer", "已生成练习题包。",
                        "generation_status", Map.of("status", Contracts.PracticeGenerationStatuses.COMPLETED)
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-bad-public-route",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-bad-public-route").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "chat_response_contract_violation")
                .containsEntry("field", "final_response.route")
                .containsEntry("job_id", "job-practice-bad-public-route")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void practiceResultWithValidButWrongPublicClassificationFailsBeforeRecordingGeneratedPack() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-wrong-classification",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-wrong-classification",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", Contracts.ChatResponseQuestionTypes.CONCEPT,
                        "route", Contracts.ChatResponseRoutes.EXPLAIN,
                        "final_answer", "已生成练习题包。",
                        "generation_status", Map.of("status", Contracts.PracticeGenerationStatuses.COMPLETED)
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-wrong-classification",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-wrong-classification").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "chat_response_contract_violation")
                .containsEntry("field", "final_response.question_type")
                .containsEntry("job_id", "job-practice-wrong-classification")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void duplicatePracticeResultDoesNotRecordGeneratedPackTwice() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-duplicate",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-1",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "已生成练习题包。"
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-duplicate",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);
        listener.onPracticeResult(result);

        assertThat(repository.findByJobId("job-practice-duplicate"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(practicePackRecorder.records()).hasSize(1);
    }

    @Test
    void nonContractPracticeResultStatusFailsJobWithoutRecordingGeneratedPack() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-pending-result",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-pending-result",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "非契约 pending 结果不应完成。"
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(validQuizItem("q1", "A")),
                "pending",
                "job-practice-pending-result",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-pending-result").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "ai_result_status_violation")
                .containsEntry("status", "pending")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void failedPracticeResultNormalizesSparseWorkerErrorBeforePolling() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-worker-failed",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-worker-failed",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                Map.of("reason", "practice_generation_failed", "error", "模型没有生成题目"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                Map.of("runtime", "question_generation_graph"),
                List.of(),
                Contracts.AiTaskResultStatuses.FAILED,
                "job-practice-worker-failed",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-worker-failed").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "practice_generation_failed")
                .containsEntry("reason", "practice_generation_failed")
                .containsEntry("error", "模型没有生成题目")
                .containsEntry("request_id", "req-practice-worker-failed")
                .containsEntry("task_id", "job-practice-worker-failed")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void failedQaResultInfersRetryableWorkerErrorMetadata() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-worker-failed",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-qa-worker-failed",
                Map.of("route", "QA_GRAPH", "question", "解释 HTTP", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                Map.of("code", "workflow_error", "message", "worker crashed"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.FAILED,
                "job-qa-worker-failed",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-worker-failed").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.error())
                .containsEntry("code", "workflow_error")
                .containsEntry("reason", "workflow_error")
                .containsEntry("error", "worker crashed")
                .containsEntry("request_id", "req-qa-worker-failed")
                .containsEntry("task_id", "job-qa-worker-failed")
                .containsEntry("retryable", true);
    }

    @Test
    void practiceResultDoesNotRecordGeneratedPackWhenPendingTransitionWasAlreadyConsumed() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-race",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-1",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        repository.rejectNextCompletion();
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "已生成练习题包。"
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-race",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        assertThat(repository.findByJobId("job-practice-race"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.PENDING);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void qaResultMapsWorkerDiagnosticsIntoCompletedChatResponse() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-1",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-1",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-http3"),
                Map.of("status", "strong", "verified_count", 1),
                Map.ofEntries(
                        Map.entry("question_type", "concept"),
                        Map.entry("route", "explain"),
                        Map.entry("final_answer", "HTTP/3 已获得主流浏览器支持。"),
                        Map.entry("tool_calls", List.of(Map.of("name", "notebook_retrieve"))),
                        Map.entry("external_tool_calls", List.of(Map.of("name", "web_search", "provider", "tavily"))),
                        Map.entry("trace_records", List.of(Map.of("stage", "external_evidence_judge"))),
                        Map.entry("execution_mode", "tool_calling"),
                        Map.entry("reasoning_summary", "使用已审核外部证据。"),
                        Map.entry("source_usage", "web"),
                        Map.entry("selected_model_profile", Map.of("model_id", "deepseek-v4-pro", "provider", "deepseek")),
                        Map.entry("primary_model_id", "deepseek-v4-pro"),
                        Map.entry("fallback_model_id", "qwen3-coder-flash"),
                        Map.entry("fallback_used", true),
                        Map.entry("fallback_reason", "primary_timeout"),
                        Map.entry("model_attempts", List.of(Map.of("model_id", "deepseek-v4-pro", "status", "failed"))),
                        Map.entry("streaming_mode", "node"),
                        Map.entry("streaming_token_count", 0),
                        Map.entry("streaming_degraded_reason", "node_synthetic_delta"),
                        Map.entry("degraded", true),
                        Map.entry("web_search_attempted", true),
                        Map.entry("web_search_used", true),
                        Map.entry("web_search_error", "")
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph", "latency_ms", 321),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-1",
                Map.of("toolCallCount", 2, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatResponse response = repository.findByJobId("job-qa-1").orElseThrow().result();
        assertThat(response.executionMode()).isEqualTo("tool_calling");
        assertThat(response.toolCalls()).containsExactly(Map.of("name", "notebook_retrieve"));
        assertThat(response.externalToolCalls()).containsExactly(Map.of("name", "web_search", "provider", "tavily"));
        assertThat(response.traceRecords()).containsExactly(Map.of("stage", "external_evidence_judge"));
        assertThat(response.reasoningSummary()).isEqualTo("使用已审核外部证据。");
        assertThat(response.sourceUsage()).isEqualTo("web");
        assertThat(response.selectedModelProfile()).containsEntry("model_id", "deepseek-v4-pro");
        assertThat(response.primaryModelId()).isEqualTo("deepseek-v4-pro");
        assertThat(response.fallbackModelId()).isEqualTo("qwen3-coder-flash");
        assertThat(response.fallbackUsed()).isTrue();
        assertThat(response.fallbackReason()).isEqualTo("primary_timeout");
        assertThat(response.modelAttempts()).containsExactly(Map.of("model_id", "deepseek-v4-pro", "status", "failed"));
        assertThat(response.modelLatencyMs()).isEqualTo(321);
        assertThat(response.streamingMode()).isEqualTo("node");
        assertThat(response.streamingTokenCount()).isZero();
        assertThat(response.streamingDegradedReason()).isEqualTo("node_synthetic_delta");
        assertThat(response.degraded()).isTrue();
        assertThat(response.toolInvocationTrace()).containsEntry("didUseWebSearch", true);
        assertThat(response.webSearchAttempted()).isTrue();
        assertThat(response.webSearchUsed()).isTrue();
    }

    @Test
    void qaResultFallsBackToFinalResponseToolInvocationTrace() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-final-response-trace",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-qa-final-response-trace",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP 是应用层协议。",
                        "tool_invocation_trace", Map.of(
                                "toolCallCount", "2",
                                "didUseAnyTool", "true",
                                "didUseWebSearch", "false"
                        )
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-final-response-trace",
                Map.of()
        );

        listener.onQaResult(result);

        ChatResponse response = repository.findByJobId("job-qa-final-response-trace").orElseThrow().result();
        assertThat(response.toolInvocationTrace())
                .containsEntry("toolCallCount", "2")
                .containsEntry("didUseAnyTool", "true")
                .containsEntry("didUseWebSearch", "false");
    }

    @Test
    void qaResultCompletesJobAndPublishesOnlyQaLearningEventsOnce() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-events",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-qa-events",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP 是应用层协议。",
                        "source_usage", "notebook_only"
                ),
                List.of(
                        Map.of(
                                "id", "event-qa-1",
                                "event_type", "question_answered",
                                "user_id", "u1",
                                "concept_id", "HTTP"
                        ),
                        Map.of(
                                "id", "event-qa-2",
                                "eventType", "concept.explained",
                                "user_id", "u1",
                                "concept_id", "HTTP"
                        ),
                        Map.of(
                                "id", "event-qa-3",
                                "eventType", "qa.exposure",
                                "user_id", "u1",
                                "concept_id", "HTTP"
                        ),
                        Map.of(
                                "id", "event-generated-1",
                                "event_type", "question_generated",
                                "user_id", "u1",
                                "concept_id", "HTTP"
                        ),
                        Map.of(
                                "id", "event-mastery-1",
                                "event_type", "mastery_updated",
                                "user_id", "u1",
                                "concept_id", "HTTP"
                        )
                ),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-events",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);
        listener.onQaResult(result);

        assertThat(repository.findByJobId("job-qa-events"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(masteryPublisher.eventsByTask()).containsOnlyKeys("job-qa-events");
        assertThat(masteryPublisher.eventsByTask().get("job-qa-events"))
                .extracting(event -> event.get("id"))
                .containsExactly("event-qa-1", "event-qa-2", "event-qa-3");
        assertThat(masteryPublisher.eventsByTask().get("job-qa-events"))
                .extracting(event -> event.get("event_type"))
                .containsExactly(
                        Contracts.LearningEventTypes.QUESTION_ANSWERED,
                        Contracts.LearningEventTypes.CONCEPT_EXPLAINED,
                        Contracts.LearningEventTypes.EVIDENCE_USED
                );
        assertThat(masteryPublisher.publishCount()).isEqualTo(1);
    }

    @Test
    void qaResultWithNonContractQuestionTypeFailsJobBeforePublishingLearningEvents() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-bad-question-type",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-qa-bad-question-type",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept_drift",
                        "route", "explain",
                        "final_answer", "HTTP 是应用层协议。"
                ),
                List.of(Map.of(
                        "id", "event-qa-1",
                        "event_type", "question_answered",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-bad-question-type",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-bad-question-type").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "chat_response_contract_violation")
                .containsEntry("field", "final_response.question_type")
                .containsEntry("job_id", "job-qa-bad-question-type")
                .containsEntry("retryable", false);
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void qaResultCannotClaimPracticeGenerationClassification() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-practice-classification",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-qa-practice-classification",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION,
                        "route", Contracts.ChatResponseRoutes.EXPLAIN,
                        "final_answer", "HTTP 是应用层协议。"
                ),
                List.of(Map.of(
                        "id", "event-qa-1",
                        "event_type", "question_answered",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-practice-classification",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-practice-classification").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "chat_response_contract_violation")
                .containsEntry("field", "final_response.question_type")
                .containsEntry("job_id", "job-qa-practice-classification")
                .containsEntry("retryable", false);
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void qaResultCannotClaimPracticeRoute() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-practice-route",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-qa-practice-route",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", Contracts.ChatResponseQuestionTypes.CONCEPT,
                        "route", Contracts.ChatResponseRoutes.PRACTICE,
                        "final_answer", "HTTP 是应用层协议。"
                ),
                List.of(Map.of(
                        "id", "event-qa-1",
                        "event_type", "question_answered",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-practice-route",
                Map.of("runtime", "existing_python_qagraph")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-practice-route").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "chat_response_contract_violation")
                .containsEntry("field", "final_response.route")
                .containsEntry("job_id", "job-qa-practice-route")
                .containsEntry("retryable", false);
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void rejectedQaResultDoesNotPublishLearningEvents() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-rejected-events",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-rejected-events",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-http3"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "web",
                        "web_search_used", true
                ),
                List.of(Map.of(
                        "id", "event-qa-1",
                        "event_type", "question_answered",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-rejected-events",
                Map.of("didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-rejected-events").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.error()).containsEntry("code", "external_evidence_policy_violation");
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void qaResultWithWebAnswerEvidenceWithoutJudgeIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-unjudged-web",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-unjudged-web",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-http3"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "web",
                        "web_search_used", true,
                        "external_tool_calls", List.of(Map.of("name", "web_search", "provider", "tavily"))
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-unjudged-web",
                Map.of("toolCallCount", 1, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-unjudged-web").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "external_evidence_policy_violation");
        assertThat(job.error()).containsEntry("reason", "external_evidence_requires_judge");
    }

    @Test
    void qaResultWithStringTrueAcceptedJudgeCanCompleteJudgedWebAnswer() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-judged-string-true",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-judged-string-true",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-http3"),
                Map.of("accepted", "true"),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "web",
                        "web_search_used", "true"
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-judged-string-true",
                Map.of("toolCallCount", 1, "didUseWebSearch", "true")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-judged-string-true").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.error()).isNull();
        assertThat(job.result().webSearchUsed()).isTrue();
    }

    @Test
    void qaResultWithAcceptedJudgeAndUsableEvidenceRefCanCompleteJudgedWebAnswer() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-judged-usable-ref",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-judged-usable-ref",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-http3"),
                Map.of("status", "strong", "usable_evidence_refs", List.of("web-http3")),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "web",
                        "web_search_used", true
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-judged-usable-ref",
                Map.of("toolCallCount", 1, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-judged-usable-ref").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.error()).isNull();
        assertThat(job.result().webSearchUsed()).isTrue();
    }

    @Test
    void qaResultWithMixedEvidenceOnlyRequiresJudgeForExternalRefs() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-judged-mixed-refs",
                new ChatRequest("u1", "s1", "结合 notebook 和联网证据解释 HTTP/3", "computer-network", false, true, null),
                "req-qa-judged-mixed-refs",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1", "web-http3"),
                Map.of("status", "strong", "usable_evidence_refs", List.of("web-http3")),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "结合 notebook 和联网证据回答。",
                        "source_usage", "mixed",
                        "web_search_used", true
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-judged-mixed-refs",
                Map.of("toolCallCount", 1, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-judged-mixed-refs").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.error()).isNull();
        assertThat(job.result().sourceUsage()).isEqualTo("mixed");
    }

    @Test
    void qaResultWithAcceptedJudgeButUnusableEvidenceRefIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-judged-unusable-ref",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-judged-unusable-ref",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-http3"),
                Map.of("status", "strong", "usable_evidence_refs", List.of("web-different")),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "web",
                        "web_search_used", true
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-judged-unusable-ref",
                Map.of("toolCallCount", 1, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-judged-unusable-ref").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "external_evidence_policy_violation");
        assertThat(job.error()).containsEntry("reason", "external_evidence_requires_judge");
        assertThat(job.error()).containsEntry("retryable", false);
    }

    @Test
    void qaResultWithExternalEvidenceObjectWithoutJudgeIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-unjudged-evidence-object",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-unjudged-evidence-object",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("source-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "open_tools",
                        "evidence", List.of(Map.of(
                                "id", "source-1",
                                "source_type", "web",
                                "source_id", "https://example.test/http3",
                                "text", "外部网页内容"
                        ))
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-unjudged-evidence-object",
                Map.of("toolCallCount", 0, "didUseWebSearch", false)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-unjudged-evidence-object").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "external_evidence_policy_violation");
        assertThat(job.error()).containsEntry("reason", "external_evidence_requires_judge");
    }

    @Test
    void qaResultWithUrlEvidenceRefWithoutJudgeIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-unjudged-url-ref",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-unjudged-url-ref",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("https://example.test/http3"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "open_tools"
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-unjudged-url-ref",
                Map.of("toolCallCount", 0, "didUseWebSearch", false)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-unjudged-url-ref").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "external_evidence_policy_violation");
        assertThat(job.error()).containsEntry("reason", "external_evidence_requires_judge");
    }

    @Test
    void qaResultWithInsufficientExternalEvidenceAnswerCanCompleteWithoutAcceptedJudge() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-insufficient-web",
                new ChatRequest("u1", "s1", "HTTP/3 现在浏览器支持怎么样？", "computer-network", false, true, null),
                "req-qa-insufficient-web",
                Map.of("route", "REALTIME_OR_FRESH", "source_policy", "open_tools"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of("status", "insufficient", "verified_count", 0),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "联网证据不足，无法确认最新支持情况。",
                        "source_usage", "web",
                        "web_search_attempted", true,
                        "web_search_used", false,
                        "ui_payload", Map.of("answer_mode", "insufficient_external_evidence")
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-insufficient-web",
                Map.of("toolCallCount", 1, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-qa-insufficient-web").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().finalAnswer()).contains("联网证据不足");
    }

    @Test
    void lateFailedResultDoesNotOverwriteCompletedJob() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-terminal",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-terminal",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        listener.onQaResult(new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP 是应用层协议。"
                ),
                List.of(),
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-terminal",
                Map.of()
        ));

        listener.onQaResult(new Contracts.AiTaskResult(
                Map.of("code", "late_failure", "error", "迟到失败"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.FAILED,
                "job-qa-terminal",
                Map.of()
        ));

        ChatAsyncJob job = repository.findByJobId("job-qa-terminal").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.finalAnswer()).isEqualTo("HTTP 是应用层协议。");
        assertThat(job.error()).isNull();
    }

    @Test
    void lateCompletedResultDoesNotOverwriteFailedJob() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-qa-failed-terminal",
                new ChatRequest("u1", "s1", "解释 HTTP", "computer-network", false, false, null),
                "req-terminal-failed",
                Map.of("route", "QA_GRAPH"),
                Instant.now().plusSeconds(60)
        ));
        listener.onQaResult(new Contracts.AiTaskResult(
                Map.of("code", "workflow_error", "error", "worker failed"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(),
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.FAILED,
                "job-qa-failed-terminal",
                Map.of()
        ));

        listener.onQaResult(new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "迟到的成功答案。"
                ),
                List.of(),
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-qa-failed-terminal",
                Map.of()
        ));

        ChatAsyncJob job = repository.findByJobId("job-qa-failed-terminal").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.error()).containsEntry("code", "workflow_error");
        assertThat(job.result()).isNull();
    }

    @Test
    void notebookOnlyQaResultWithWebUsageIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-web",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP/3", "computer-network", false, true, null),
                "req-notebook-web",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-1"),
                Map.of("status", "strong", "verified_count", 1),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "web",
                        "web_search_attempted", true,
                        "web_search_used", true
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-web",
                Map.of("toolCallCount", 1, "didUseWebSearch", true)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-web").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "source_policy_violation");
        assertThat(job.error()).containsEntry("reason", "notebook_only_external_source_used");
    }

    @Test
    void notebookOnlyQaResultWithStringTrueWebUsageIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-string-true-web",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP/3", "computer-network", false, true, null),
                "req-notebook-string-true-web",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 在 notebook 证据中有说明。",
                        "source_usage", "notebook_only",
                        "web_search_attempted", "true",
                        "web_search_used", "false"
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-string-true-web",
                Map.of("toolCallCount", 1, "didUseWebSearch", "true")
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-string-true-web").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "source_policy_violation");
        assertThat(job.error()).containsEntry("reason", "notebook_only_external_source_used");
    }

    @Test
    void notebookOnlyQaResultWithExternalSourceUsageIsRejectedEvenWithAcceptedJudge() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-external",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP/3", "computer-network", false, true, null),
                "req-notebook-external",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("external-http3"),
                Map.of("status", "strong", "accepted", true),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "external",
                        "external_tool_calls", List.of(Map.of("name", "browser_search", "provider", "smoke"))
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-external",
                Map.of("toolCallCount", 1, "toolCalls", List.of(Map.of("name", "browser_search")))
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-external").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "source_policy_violation");
        assertThat(job.error()).containsEntry("reason", "notebook_only_external_source_used");
    }

    @Test
    void notebookOnlyQaResultWithExternalEvidenceRefIsRejectedEvenWithNotebookSourceUsageAndAcceptedJudge() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-external-ref",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP/3", "computer-network", false, true, null),
                "req-notebook-external-ref",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("external:accepted-but-not-notebook"),
                Map.of("status", "strong", "accepted", true),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP/3 已获得主流浏览器支持。",
                        "source_usage", "notebook_only"
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-external-ref",
                Map.of("toolCallCount", 0, "didUseWebSearch", false)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-external-ref").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error()).containsEntry("code", "source_policy_violation");
        assertThat(job.error()).containsEntry("reason", "notebook_only_external_source_used");
    }

    @Test
    void notebookOnlyQaResultAllowsUploadedUrlEvidenceObjectAsInternalEvidence() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-uploaded-url",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP", "computer-network", false, false, null),
                "req-notebook-uploaded-url",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("url-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP 是应用层协议。",
                        "source_usage", "notebook_only",
                        "evidence", List.of(Map.of(
                                "id", "url-1",
                                "source_type", "url",
                                "source_id", "https://uploaded.example.test/lesson",
                                "text", "用户上传 URL 中的内部资料"
                        ))
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-uploaded-url",
                Map.of(
                        "toolCallCount", 1,
                        "didUseWebSearch", false,
                        "toolCalls", List.of(Map.of("name", "vector_search", "provider", "knowledge-service"))
                )
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-uploaded-url").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().finalAnswer()).contains("HTTP 是应用层协议");
        assertThat(job.result().sourceUsage()).isEqualTo("notebook_only");
    }

    @Test
    void notebookOnlyQaResultAllowsInternalEvidenceRefWithWebTopicPrefix() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-web-topic-ref",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 WebSocket", "web-development", false, false, null),
                "req-notebook-web-topic-ref",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("web-development-chunk-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "WebSocket 资料来自 notebook chunk。",
                        "source_usage", "notebook_only"
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-web-topic-ref",
                Map.of("toolCallCount", 0, "didUseWebSearch", false)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-web-topic-ref").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().finalAnswer()).contains("WebSocket");
        assertThat(job.result().sourceUsage()).isEqualTo("notebook_only");
    }

    @Test
    void notebookOnlyQaResultWithInternalVectorSearchTraceCanCompleteWithNotebookEvidence() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-vector",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP", "computer-network", false, false, null),
                "req-notebook-vector",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of("nb-1"),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP 是应用层协议。",
                        "source_usage", "notebook_only"
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-vector",
                Map.of(
                        "toolCallCount", 1,
                        "didUseWebSearch", false,
                        "toolCalls", List.of(Map.of("name", "vector_search", "provider", "knowledge-service"))
                )
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-vector").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().finalAnswer()).contains("HTTP 是应用层协议");
        assertThat(job.result().sourceUsage()).isEqualTo("notebook_only");
    }

    @Test
    void notebookOnlyQaResultWithoutEvidenceAndNormalAnswerIsRejectedByConsumerPolicy() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-no-evidence",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP", "computer-network", false, false, null),
                "req-notebook-no-evidence",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "HTTP 是一种应用层协议。",
                        "source_usage", "model",
                        "ui_payload", Map.of("answer_mode", "answer")
                ),
                List.of(),
                Map.of("runtime", "existing_python_qagraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-no-evidence",
                Map.of("toolCallCount", 0, "didUseWebSearch", false)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-no-evidence").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.error()).containsEntry("code", "source_policy_violation");
        assertThat(job.error()).containsEntry("reason", "notebook_only_insufficient_evidence_violation");
    }

    @Test
    void notebookOnlyQaInsufficientEvidenceResultCanCompleteWithoutEvidenceRefs() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-notebook-insufficient",
                new ChatRequest("u1", "s1", "只根据 notebook 解释 HTTP", "computer-network", false, false, null),
                "req-notebook-insufficient",
                Map.of("route", "QA_GRAPH", "source_policy", "notebook_only"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "concept",
                        "route", "explain",
                        "final_answer", "当前 notebook 资料不足，无法只依据 notebook 回答这个问题。",
                        "source_usage", "notebook_only",
                        "ui_payload", Map.of("answer_mode", "insufficient_notebook")
                ),
                List.of(),
                Map.of("runtime", "prefetched_evidence_gate"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-notebook-insufficient",
                Map.of("toolCallCount", 0, "didUseWebSearch", false)
        );

        listener.onQaResult(result);

        ChatAsyncJob job = repository.findByJobId("job-notebook-insufficient").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().sourceUsage()).isEqualTo("notebook_only");
        assertThat(job.result().finalAnswer()).contains("资料不足");
    }

    @Test
    void practiceResultCompletesJobWhenGeneratedPackRecordingFails() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-1",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-1",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        practicePackRecorder.failOnRecord = true;
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "已生成练习题包。"
                ),
                List.of(),
                Map.of(),
                List.of(validQuizItem("q1", "A")),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-1",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-1").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().quizItems()).hasSize(1);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void practiceResultWithIncompleteGeneratedOptionsFailsJobBeforeCompletionAndRecording() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-incomplete-options",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-incomplete-options",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Map<String, Object> item = validQuizItemPayload("q1", "A");
        item.put("options", List.of(
                Map.of("key", "A", "text", "应用层"),
                Map.of("key", "B", "text", "传输层")
        ));
        Contracts.AiTaskResult result = practiceResult("job-practice-incomplete-options", List.of(aiQuizItem(item)));

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-incomplete-options").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "practice_generation_contract_violation")
                .containsEntry("reason", "practice_generation_result_contract_violation")
                .containsEntry("field", "quiz_items[0].options")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void practiceResultWithNullGeneratedItemFailsJobBeforeCompletionAndRecording() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-null-item",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-null-item",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        List<Contracts.AiQuizItem> items = new java.util.ArrayList<>();
        items.add(null);
        Contracts.AiTaskResult result = practiceResult("job-practice-null-item", items);

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-null-item").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "practice_generation_contract_violation")
                .containsEntry("reason", "practice_generation_result_contract_violation")
                .containsEntry("field", "quiz_items[0]")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void practiceResultWithNullGeneratedOptionFailsJobBeforeCompletionAndRecording() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-null-option",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-null-option",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        List<Contracts.AiQuizOption> options = new java.util.ArrayList<>();
        options.add(new Contracts.AiQuizOption("A", "应用层"));
        options.add(null);
        options.add(new Contracts.AiQuizOption("C", "网络层"));
        options.add(new Contracts.AiQuizOption("D", "数据链路层"));
        Contracts.AiTaskResult result = practiceResult("job-practice-null-option", List.of(aiQuizItemWithOptions(options)));

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-null-option").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "practice_generation_contract_violation")
                .containsEntry("reason", "practice_generation_result_contract_violation")
                .containsEntry("field", "quiz_items[0].options[1]")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void practiceResultWithBlankGeneratedOptionTextFailsJobBeforeCompletionAndRecording() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-blank-option",
                new ChatRequest("u1", "s1", "给我两道 HTTP 练习", "computer-network", false, false, "client-1"),
                "req-practice-blank-option",
                Map.of("route", "PRACTICE_GENERATION", "question", "给我两道 HTTP 练习", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Map<String, Object> item = validQuizItemPayload("q1", "A");
        item.put("options", List.of(
                Map.of("key", "A", "text", "应用层"),
                Map.of("key", "B", "text", "传输层"),
                Map.of("key", "C", "text", ""),
                Map.of("key", "D", "text", "数据链路层")
        ));
        Contracts.AiTaskResult result = practiceResult("job-practice-blank-option", List.of(aiQuizItem(item)));

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-blank-option").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "practice_generation_contract_violation")
                .containsEntry("reason", "practice_generation_result_contract_violation")
                .containsEntry("field", "quiz_items[0].options[2].text")
                .containsEntry("retryable", false);
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void practiceResultNeedsClarificationCanCompleteWithoutQuizItemsOrRecordingPack() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-practice-clarify",
                new ChatRequest("u1", "s1", "出题", "computer-network", false, false, "client-1"),
                "req-practice-clarify",
                Map.of("route", "PRACTICE_GENERATION", "question", "出题", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "请先选择题目数量。",
                        "generation_status", Map.of("status", Contracts.PracticeGenerationStatuses.NEEDS_CLARIFICATION),
                        "quiz_clarification", Map.of("message", "请先选择题目数量。")
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-practice-clarify",
                Map.of("runtime", "question_generation_graph")
        );

        listener.onPracticeResult(result);

        ChatAsyncJob job = repository.findByJobId("job-practice-clarify").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().quizItems()).isEmpty();
        assertThat(job.result().quizClarification()).containsEntry("message", "请先选择题目数量。");
        assertThat(practicePackRecorder.records()).isEmpty();
    }

    @Test
    void masteryResultCompletesJobAndPublishesLearningEvents() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-1",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-1",
                Map.of("route", "MASTERY_EVALUATION", "subject_id", "computer-network"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = completedResult(List.of(Map.of(
                "id", "event-1",
                "event_type", "mastery_updated",
                "userId", "forged-user",
                "subjectId", "wrong-subject",
                "sessionId", "wrong-session",
                "notebook_id", "wrong-notebook",
                "concept_id", "HTTP",
                "payload", Map.of(
                        "user_id", "payload-user",
                        "subject_id", "payload-subject",
                        "sessionId", "payload-session",
                        "notebook_id", "payload-notebook",
                        "p_mastery", 0.72
                )
        )));

        listener.onMasteryResult(result);

        assertThat(repository.findByJobId("job-1"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(repository.findByJobId("job-1").orElseThrow().result().finalAnswer()).contains("掌握度");
        assertThat(masteryPublisher.eventsByTask()).containsKey("job-1");
        assertThat(masteryPublisher.jobsByTask().get("job-1").userId()).isEqualTo("u1");
        assertThat(masteryPublisher.eventsByTask().get("job-1")).hasSize(1);
        assertThat(masteryPublisher.eventsByTask().get("job-1").getFirst())
                .containsEntry("user_id", "u1")
                .containsEntry("subject_id", "computer-network")
                .containsEntry("session_id", "s1")
                .doesNotContainKeys("userId", "subjectId", "sessionId", "notebook_id");
        assertThat(masteryPublisher.eventsByTask().get("job-1").getFirst().get("payload"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("user_id", "u1")
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network")
                .containsEntry("session_id", "s1")
                .doesNotContainKeys("userId", "subjectId", "sessionId", "notebookId");
    }

    @Test
    void masteryResultUsesPendingRequestSubjectWhenRequestPayloadOmittedIt() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-subject-from-request",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-subject-from-request",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = completedResult("job-subject-from-request", List.of(Map.of(
                "id", "event-1",
                "event_type", "mastery_updated",
                "subjectId", "forged-subject",
                "payload", Map.of(
                        "subject_id", "payload-subject",
                        "notebook_id", "payload-notebook",
                        "p_mastery", 0.72
                )
        )));

        listener.onMasteryResult(result);

        assertThat(masteryPublisher.eventsByTask().get("job-subject-from-request").getFirst())
                .containsEntry("subject_id", "computer-network");
        assertThat(masteryPublisher.eventsByTask().get("job-subject-from-request").getFirst().get("payload"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network");
    }

    @Test
    void masteryResultDefaultsLegacyJobSubjectInsteadOfTrustingWorkerEvent() {
        repository.createIfAbsent(new ChatAsyncJob(
                "job-legacy-subject",
                "u1",
                "s1",
                "s1",
                null,
                "req-legacy-subject",
                "req-legacy-subject",
                ChatJobStatus.PENDING,
                Map.of("route", "MASTERY_EVALUATION"),
                "",
                "",
                "",
                "",
                null,
                null,
                Instant.now().plusSeconds(60),
                null,
                null
        ));
        Contracts.AiTaskResult result = completedResult("job-legacy-subject", List.of(Map.of(
                "id", "event-1",
                "event_type", "mastery_updated",
                "subjectId", "forged-subject",
                "payload", Map.of(
                        "subject_id", "payload-subject",
                        "notebook_id", "payload-notebook",
                        "p_mastery", 0.72
                )
        )));

        listener.onMasteryResult(result);

        assertThat(masteryPublisher.eventsByTask().get("job-legacy-subject").getFirst())
                .containsEntry("subject_id", "data-structure");
        assertThat(masteryPublisher.eventsByTask().get("job-legacy-subject").getFirst().get("payload"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("subject_id", "data-structure")
                .containsEntry("notebook_id", "data-structure");
    }

    @Test
    void masteryResultDefaultsPublicClassificationFromDurableJobRoute() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-mastery-default-route",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-mastery-default-route",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of("final_answer", "MasteryEvaluationGraph 已完成掌握度评估。"),
                List.of(Map.of(
                        "id", "event-1",
                        "event_type", "mastery_updated",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "mastery_evaluation_graph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-mastery-default-route",
                Map.of("runtime", "mastery_evaluation_graph")
        );

        listener.onMasteryResult(result);

        ChatResponse response = repository.findByJobId("job-mastery-default-route").orElseThrow().result();
        assertThat(response.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.MASTERY_EVALUATION);
        assertThat(response.route()).isEqualTo(Contracts.ChatResponseRoutes.MASTERY);
        assertThat(masteryPublisher.eventsByTask()).containsKey("job-mastery-default-route");
    }

    @Test
    void masteryResultWithValidButWrongPublicRouteFailsBeforePublishingLearningEvents() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-mastery-wrong-route",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-mastery-wrong-route",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", Contracts.ChatResponseQuestionTypes.MASTERY_EVALUATION,
                        "route", Contracts.ChatResponseRoutes.PRACTICE,
                        "final_answer", "MasteryEvaluationGraph 已完成掌握度评估。"
                ),
                List.of(Map.of(
                        "id", "event-1",
                        "event_type", "mastery_updated",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )),
                Map.of("runtime", "mastery_evaluation_graph"),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                "job-mastery-wrong-route",
                Map.of("runtime", "mastery_evaluation_graph")
        );

        listener.onMasteryResult(result);

        ChatAsyncJob job = repository.findByJobId("job-mastery-wrong-route").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.result()).isNull();
        assertThat(job.error())
                .containsEntry("code", "ai_result_contract_violation")
                .containsEntry("reason", "chat_response_contract_violation")
                .containsEntry("field", "final_response.route")
                .containsEntry("job_id", "job-mastery-wrong-route")
                .containsEntry("retryable", false);
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void masteryResultOnlyPublishesMasteryGraphOutputEvents() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-1",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-1",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = completedResult(List.of(
                Map.of(
                        "id", "consumed-1",
                        "event_type", "practice_attempt_submitted",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                ),
                Map.of(
                        "id", "event-1",
                        "event_type", "mastery_updated",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                ),
                Map.of(
                        "id", "event-2",
                        "eventType", "next.step.recommended",
                        "user_id", "u1",
                        "concept_id", "HTTP"
                )
        ));

        listener.onMasteryResult(result);

        assertThat(repository.findByJobId("job-1"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(masteryPublisher.eventsByTask()).containsOnlyKeys("job-1");
        assertThat(masteryPublisher.eventsByTask().get("job-1"))
                .extracting(event -> event.get("id"))
                .containsExactly("event-1", "event-2");
        assertThat(masteryPublisher.eventsByTask().get("job-1"))
                .extracting(event -> event.get("event_type"))
                .containsExactly("mastery_updated", "next_step_recommended");
    }

    @Test
    void duplicateMasteryResultDoesNotPublishLearningEventsTwice() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-1",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-1",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = completedResult(List.of(Map.of(
                "id", "event-1",
                "event_type", "mastery_updated",
                "user_id", "u1",
                "concept_id", "HTTP"
        )));

        listener.onMasteryResult(result);
        listener.onMasteryResult(result);

        assertThat(repository.findByJobId("job-1"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(masteryPublisher.eventsByTask()).containsOnlyKeys("job-1");
        assertThat(masteryPublisher.publishCount()).isEqualTo(1);
    }

    @Test
    void masteryResultCompletesJobWhenLearningEventPublishFails() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-1",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-1",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        masteryPublisher.failOnPublish = true;

        listener.onMasteryResult(completedResult(List.of(Map.of(
                "id", "event-1",
                "event_type", "mastery_updated",
                "user_id", "u1",
                "concept_id", "HTTP"
        ))));

        ChatAsyncJob job = repository.findByJobId("job-1").orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(job.result().finalAnswer()).contains("掌握度");
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    @Test
    void failedMasteryResultDoesNotPublishLearningEvents() {
        repository.createIfAbsent(ChatAsyncJob.pending(
                "job-1",
                new ChatRequest("u1", "s1", "评估 HTTP 掌握度", "computer-network", false, false, null),
                "req-1",
                Map.of("route", "MASTERY_EVALUATION"),
                Instant.now().plusSeconds(60)
        ));
        Contracts.AiTaskResult result = new Contracts.AiTaskResult(
                Map.of("code", "workflow_error", "error", "failed"),
                List.of(),
                Map.of(),
                Map.of(),
                List.of(Map.of("id", "event-1", "event_type", "mastery_updated", "user_id", "u1")),
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.FAILED,
                "job-1",
                Map.of()
        );

        listener.onMasteryResult(result);

        assertThat(repository.findByJobId("job-1"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.FAILED);
        assertThat(masteryPublisher.eventsByTask()).isEmpty();
    }

    private Contracts.AiTaskResult completedResult(List<Map<String, Object>> learningEvents) {
        return completedResult("job-1", learningEvents);
    }

    private Contracts.AiTaskResult completedResult(String taskId, List<Map<String, Object>> learningEvents) {
        return new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "mastery_evaluation",
                        "route", "mastery",
                        "final_answer", "MasteryEvaluationGraph 已完成掌握度评估。"
                ),
                learningEvents,
                Map.of(),
                List.of(),
                Contracts.AiTaskResultStatuses.COMPLETED,
                taskId,
                Map.of("runtime", "mastery_evaluation_graph")
        );
    }

    private Contracts.AiTaskResult practiceResult(String taskId, List<Contracts.AiQuizItem> quizItems) {
        return new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                Map.of(
                        "question_type", "practice_generation",
                        "route", "practice",
                        "final_answer", "已生成练习题包。",
                        "generation_status", Map.of("status", Contracts.PracticeGenerationStatuses.COMPLETED)
                ),
                List.of(),
                Map.of("runtime", "QuestionGenerationGraph"),
                quizItems,
                Contracts.AiTaskResultStatuses.COMPLETED,
                taskId,
                Map.of("runtime", "question_generation_graph")
        );
    }

    private Contracts.AiQuizItem validQuizItem(String questionId, String correctOption) {
        return aiQuizItem(validQuizItemPayload(questionId, correctOption));
    }

    private Contracts.AiQuizItem aiQuizItemWithOptions(List<Contracts.AiQuizOption> options) {
        return new Contracts.AiQuizItem(
                null,
                null,
                null,
                null,
                "A",
                null,
                null,
                null,
                null,
                null,
                null,
                options,
                "HTTP 属于哪一层？",
                "q-null-option",
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    private Map<String, Object> validQuizItemPayload(String questionId, String correctOption) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("question_id", questionId);
        item.put("question", "HTTP 属于哪一层？");
        item.put("correct_option", correctOption);
        item.put("options", List.of(
                Map.of("key", "A", "text", "应用层"),
                Map.of("key", "B", "text", "传输层"),
                Map.of("key", "C", "text", "网络层"),
                Map.of("key", "D", "text", "数据链路层")
        ));
        return item;
    }

    @SuppressWarnings("unchecked")
    private Contracts.AiQuizItem aiQuizItem(Map<String, Object> item) {
        List<Contracts.AiQuizOption> options = ((List<Map<String, Object>>) item.getOrDefault("options", List.of()))
                .stream()
                .map(this::aiQuizOption)
                .toList();
        Contracts.AiQuizItem aiItem = new Contracts.AiQuizItem(
                text(item.get("chapter_id")),
                text(item.get("concept_id")),
                text(item.get("concept_mapping_status")),
                text(item.get("concept_name")),
                text(item.get("correct_option")),
                text(item.get("difficulty")),
                text(item.get("explanation")),
                text(item.get("hint")),
                text(item.get("knowledge_point")),
                text(item.get("notebook_id")),
                null,
                options,
                text(item.get("question")),
                text(item.get("question_id")),
                text(item.get("source_name")),
                text(item.get("source_session_id")),
                text(item.get("source_type")),
                null,
                text(item.get("subject_id")),
                null,
                text(item.get("topic_id"))
        );
        item.forEach((key, value) -> {
            if (!aiQuizItemField(key)) {
                aiItem.putAdditionalProperty(key, value);
            }
        });
        return aiItem;
    }

    private Contracts.AiQuizOption aiQuizOption(Map<String, Object> option) {
        Contracts.AiQuizOption aiOption = new Contracts.AiQuizOption(
                text(option.get("key")),
                text(option.get("text"))
        );
        option.forEach((key, value) -> {
            if (!"key".equals(key) && !"text".equals(key)) {
                aiOption.putAdditionalProperty(key, value);
            }
        });
        return aiOption;
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private boolean aiQuizItemField(String key) {
        return switch (key) {
            case "chapter_id",
                 "concept_id",
                 "concept_mapping_status",
                 "concept_name",
                 "correct_option",
                 "difficulty",
                 "explanation",
                 "hint",
                 "knowledge_point",
                 "notebook_id",
                 "option_rationales",
                 "options",
                 "question",
                 "question_id",
                 "source_name",
                 "source_session_id",
                 "source_type",
                 "source_year",
                 "subject_id",
                 "tags",
                 "topic_id" -> true;
            default -> false;
        };
    }

    private static final class RecordingMasteryLearningEventPublisher implements MasteryLearningEventPublisher {
        private final Map<String, ChatAsyncJob> jobsByTask = new LinkedHashMap<>();
        private final Map<String, List<Map<String, Object>>> eventsByTask = new LinkedHashMap<>();
        private int publishCount;
        private boolean failOnPublish;

        @Override
        public void publishLearningEvents(ChatAsyncJob job, List<Map<String, Object>> learningEvents) {
            if (failOnPublish) {
                throw new IllegalStateException("mastery-service unavailable");
            }
            publishCount += 1;
            jobsByTask.put(job.jobId(), job);
            eventsByTask.put(job.jobId(), learningEvents);
        }

        Map<String, ChatAsyncJob> jobsByTask() {
            return jobsByTask;
        }

        Map<String, List<Map<String, Object>>> eventsByTask() {
            return eventsByTask;
        }

        int publishCount() {
            return publishCount;
        }
    }

    private static final class RecordingPracticePackRecorder implements PracticePackRecorder {
        private final List<Record> records = new java.util.ArrayList<>();
        private boolean failOnRecord;

        @Override
        public void recordGeneratedPack(ChatAsyncJob job, Contracts.AiTaskResult result) {
            if (failOnRecord) {
                throw new IllegalStateException("practice-service unavailable");
            }
            records.add(new Record(job, result));
        }

        List<Record> records() {
            return records;
        }

        record Record(ChatAsyncJob job, Contracts.AiTaskResult result) {
        }
    }

    private static final class InMemoryChatJobRepository implements ChatJobRepository {
        private final Map<String, ChatAsyncJob> jobs = new LinkedHashMap<>();
        private boolean rejectNextCompletion;

        @Override
        public ChatJobCreateResult createIfAbsent(ChatAsyncJob job) {
            ChatAsyncJob existing = jobs.get(job.jobId());
            if (existing != null) {
                return new ChatJobCreateResult(existing, false);
            }
            ChatAsyncJob created = copy(job, job.status(), job.finalAnswer(), "", "", job.route(), job.result(), job.error());
            jobs.put(created.jobId(), created);
            return new ChatJobCreateResult(created, true);
        }

        @Override
        public Optional<ChatAsyncJob> findByJobId(String jobId) {
            return Optional.ofNullable(jobs.get(jobId));
        }

        @Override
        public Optional<ChatAsyncJob> findByUserIdAndJobId(String userId, String jobId) {
            return findByJobId(jobId).filter(job -> job.userId().equals(userId));
        }

        @Override
        public Optional<Map<String, Object>> findLatestToolTrace(String userId, String sessionId) {
            return Optional.empty();
        }

        @Override
        public List<ChatAsyncJob> findRecentByUserId(String userId, int limit) {
            return jobs.values().stream()
                    .filter(job -> job.userId().equals(userId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public boolean markCompleted(String jobId, ChatResponse response) {
            if (rejectNextCompletion) {
                rejectNextCompletion = false;
                return false;
            }
            ChatAsyncJob job = jobs.get(jobId);
            if (job == null || job.status() != ChatJobStatus.PENDING) {
                return false;
            }
            jobs.put(jobId, copy(job, ChatJobStatus.COMPLETED, response.finalAnswer(), "", "", job.route(), response, null));
            return true;
        }

        @Override
        public boolean markFailed(String jobId, Map<String, Object> error) {
            ChatAsyncJob job = jobs.get(jobId);
            if (job == null || job.status() != ChatJobStatus.PENDING) {
                return false;
            }
            jobs.put(jobId, copy(
                    job,
                    ChatJobStatus.FAILED,
                    job.finalAnswer(),
                    String.valueOf(error.getOrDefault("code", error.getOrDefault("reason", "chat_job_failed"))),
                    String.valueOf(error.getOrDefault("error", error.getOrDefault("message", ""))),
                    job.route(),
                    null,
                    error
            ));
            return true;
        }

        @Override
        public long deleteByUserIdAndSessionId(String userId, String sessionId) {
            long before = jobs.size();
            jobs.entrySet().removeIf(entry ->
                    entry.getValue().userId().equals(userId) && entry.getValue().sessionId().equals(sessionId)
            );
            return before - jobs.size();
        }

        void rejectNextCompletion() {
            rejectNextCompletion = true;
        }

        private ChatAsyncJob copy(
                ChatAsyncJob job,
                ChatJobStatus status,
                String finalAnswer,
                String errorCode,
                String errorMessage,
                String route,
                ChatResponse result,
                Map<String, Object> error
        ) {
            return new ChatAsyncJob(
                    job.jobId(),
                    job.userId(),
                    job.sessionId(),
                    job.conversationId(),
                    job.clientRequestId(),
                    job.requestId(),
                    job.traceId(),
                    status,
                    job.requestPayload(),
                    finalAnswer,
                    errorCode,
                    errorMessage,
                    route,
                    result,
                    error,
                    job.expiresAt(),
                    job.createdAt() == null ? Instant.now() : job.createdAt(),
                    Instant.now()
            );
        }
    }
}
