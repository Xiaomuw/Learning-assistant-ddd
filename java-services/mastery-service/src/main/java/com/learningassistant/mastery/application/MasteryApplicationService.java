package com.learningassistant.mastery.application;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.mastery.domain.LearningEvent;
import com.learningassistant.mastery.domain.LearningEventRepository;
import com.learningassistant.mastery.domain.MasterySnapshot;
import com.learningassistant.mastery.domain.MasterySnapshotRepository;
import com.learningassistant.mastery.domain.UserMemory;
import com.learningassistant.mastery.domain.UserMemoryRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MasteryApplicationService {
    private static final String DEFAULT_SUBJECT_ID = "data-structure";
    private static final int MAX_MEMORY_ITEMS = 20;
    private static final int DEFAULT_TRIGGER_SCAN_LIMIT = 50;
    private static final int MAX_TRIGGER_SCAN_LIMIT = 200;
    private static final int DEFAULT_EVENTS_PER_EVALUATION_BATCH = 50;
    private static final int MAX_EVENTS_PER_EVALUATION_BATCH = 100;
    private static final List<String> TRUE_VALUES = List.of("true", "1", "yes", "y", "on", "correct");
    private static final List<String> FALSE_VALUES = List.of("false", "0", "no", "n", "off", "incorrect", "");
    private static final Map<String, String> LEARNING_EVENT_TYPE_ALIASES = Map.of(
            "practice_attempt", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "practice_attempted", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "qa_answered", Contracts.LearningEventTypes.QUESTION_ANSWERED,
            "qa_exposure", Contracts.LearningEventTypes.EVIDENCE_USED
    );

    private final LearningEventRepository eventRepository;
    private final UserMemoryRepository memoryRepository;
    private final MasterySnapshotRepository snapshotRepository;
    private final MasteryEvaluationRequester masteryEvaluationRequester;
    private final Clock clock;

    @Autowired
    public MasteryApplicationService(
            LearningEventRepository eventRepository,
            UserMemoryRepository memoryRepository,
            MasterySnapshotRepository snapshotRepository,
            MasteryEvaluationRequester masteryEvaluationRequester
    ) {
        this(eventRepository, memoryRepository, snapshotRepository, masteryEvaluationRequester, Clock.systemUTC());
    }

    MasteryApplicationService(
            LearningEventRepository eventRepository,
            UserMemoryRepository memoryRepository,
            MasterySnapshotRepository snapshotRepository,
            MasteryEvaluationRequester masteryEvaluationRequester,
            Clock clock
    ) {
        this.eventRepository = eventRepository;
        this.memoryRepository = memoryRepository;
        this.snapshotRepository = snapshotRepository;
        this.masteryEvaluationRequester = masteryEvaluationRequester;
        this.clock = clock;
    }

    @Transactional
    public AppendEventsResult appendEvents(List<LearningEventCommand> commands) {
        int inserted = 0;
        int duplicates = 0;
        for (LearningEventCommand command : commands == null ? List.<LearningEventCommand>of() : commands) {
            LearningEvent event = toEvent(command);
            if (event.id().isBlank() || event.eventType().isBlank() || event.userId().isBlank()) {
                continue;
            }
            if (!eventRepository.appendIfAbsent(event)) {
                duplicates++;
                continue;
            }
            inserted++;
            project(event);
        }
        return new AppendEventsResult(inserted + duplicates, inserted, duplicates);
    }

    @Transactional
    public MasteryEvaluationTriggerResult triggerPendingMasteryEvaluations(int limit) {
        return triggerPendingMasteryEvaluations("", "", limit, DEFAULT_EVENTS_PER_EVALUATION_BATCH);
    }

    @Transactional
    public MasteryEvaluationTriggerResult triggerPendingMasteryEvaluations(String userId, String subjectId, int limit) {
        return triggerPendingMasteryEvaluations(userId, subjectId, limit, DEFAULT_EVENTS_PER_EVALUATION_BATCH);
    }

    @Transactional
    public MasteryEvaluationTriggerResult triggerPendingMasteryEvaluations(
            String userId,
            String subjectId,
            int limit,
            int maxEventsPerBatch
    ) {
        String normalizedUserId = normalizeOptional(userId);
        String normalizedSubjectId = normalizeOptional(subjectId);
        int boundedLimit = Math.max(1, Math.min(limit <= 0 ? DEFAULT_TRIGGER_SCAN_LIMIT : limit, MAX_TRIGGER_SCAN_LIMIT));
        int boundedMaxEventsPerBatch = Math.max(
                1,
                Math.min(maxEventsPerBatch <= 0 ? DEFAULT_EVENTS_PER_EVALUATION_BATCH : maxEventsPerBatch, MAX_EVENTS_PER_EVALUATION_BATCH)
        );
        List<LearningEvent> pending = eventRepository.listPendingMasteryEvaluation(
                normalizedUserId,
                normalizedSubjectId,
                boundedLimit
        );
        List<String> consumedEventIds = new ArrayList<>();
        List<MasteryEvaluationBatch> batches = groupedMasteryEvaluationBatches(pending, consumedEventIds, boundedMaxEventsPerBatch);
        int triggeredBatches = 0;
        int triggeredEvents = 0;
        int failedBatches = 0;
        for (MasteryEvaluationBatch batch : batches) {
            try {
                masteryEvaluationRequester.requestEvaluation(batch);
                triggeredBatches++;
                triggeredEvents += batch.events().size();
                consumedEventIds.addAll(batch.events().stream().map(LearningEvent::id).toList());
            } catch (RuntimeException ignored) {
                failedBatches++;
            }
        }
        eventRepository.markMasteryEvaluationRequested(consumedEventIds, clock.instant());
        return new MasteryEvaluationTriggerResult(
                pending.size(),
                triggeredBatches,
                triggeredEvents,
                failedBatches,
                consumedEventIds.size()
        );
    }

    @Transactional(readOnly = true)
    public MemoryView memory(String authenticatedUserId, String userId) {
        requireUser(authenticatedUserId, userId);
        UserMemory memory = memoryRepository.findByUserId(userId).orElseGet(() -> UserMemory.empty(userId));
        return new MemoryView(memory.weakPoints(), memory.errorCount(), memory.recentTopics(), memory.lastSession());
    }

    @Transactional(readOnly = true)
    public KnowledgeMasteryResult knowledgeMastery(String authenticatedUserId, String userId, String subjectId, int limit) {
        requireUser(authenticatedUserId, userId);
        String normalizedSubjectId = normalizeOptional(subjectId);
        List<KnowledgeMasteryItem> items = snapshotRepository
                .listByUserId(userId, normalizedSubjectId, boundedLimit(limit))
                .stream()
                .map(this::toKnowledgeMasteryItem)
                .toList();
        return new KnowledgeMasteryResult(userId, normalizedSubjectId.isBlank() ? null : normalizedSubjectId, items);
    }

    @Transactional(readOnly = true)
    public LearningCenterResult learningCenter(String authenticatedUserId, String userId, String subjectId) {
        requireUser(authenticatedUserId, userId);
        String normalizedSubjectId = normalizeOptional(subjectId);
        List<MasterySnapshot> snapshots = snapshotRepository.listByUserId(userId, normalizedSubjectId, 100);
        return new LearningCenterResult(
                Contracts.LearningCenterFactSources.GRAPH,
                clock.instant().toString(),
                nextMove(snapshots),
                normalizedSubjectId.isBlank() ? null : normalizedSubjectId,
                buildLearningCenterSubjects(snapshots),
                userId
        );
    }

    private void project(LearningEvent event) {
        if (event.knowledgePoint().isBlank()) {
            return;
        }
        Instant now = event.createdAt() == null ? clock.instant() : event.createdAt();
        MasterySnapshot snapshot = snapshotRepository.findByKey(event.userId(), event.subjectId(), event.knowledgePoint())
                .orElseGet(() -> MasterySnapshot.empty(
                        snapshotId(event.userId(), event.subjectId(), event.knowledgePoint()),
                        event.userId(),
                        event.subjectId(),
                        event.knowledgePoint(),
                        event.chapterId(),
                        event.topicId(),
                        event.conceptId(),
                        event.conceptName(),
                        now
                ))
                .withMetadata(event.chapterId(), event.topicId(), event.conceptId(), event.conceptName());
        if (isMasteryUpdateEvent(event)) {
            snapshotRepository.save(snapshot.recordMasteryUpdate(explicitMasteryScore(event.payload()), now));
        } else if (isAttemptEvent(event)) {
            snapshotRepository.save(snapshot.recordAttempt(isCorrect(event.payload()), explicitMasteryScore(event.payload()), now));
        } else {
            snapshotRepository.save(snapshot.recordExposure(now));
        }
        memoryRepository.save(nextMemory(memoryRepository.findByUserId(event.userId()).orElseGet(() -> UserMemory.empty(event.userId())), event, now));
    }

    private LearningEvent toEvent(LearningEventCommand command) {
        Map<String, Object> payload = command.payload() == null ? Map.of() : new LinkedHashMap<>(command.payload());
        String subjectId = firstText(command.subjectId(), payload.get("subject_id"), payload.get("notebook_id"), DEFAULT_SUBJECT_ID);
        String conceptId = firstText(command.conceptId(), payload.get("concept_id"));
        String conceptName = firstText(payload.get("concept_name"), payload.get("concept"));
        String knowledgePoint = firstText(
                payload.get("knowledge_point"),
                payload.get("knowledgePoint"),
                conceptId,
                conceptName,
                payload.get("topic")
        );
        return new LearningEvent(
                normalizeOptional(command.id()),
                canonicalEventType(command.eventType()),
                normalizeOptional(command.userId()),
                normalizeSubjectId(subjectId),
                knowledgePoint,
                firstText(payload.get("chapter_id"), payload.get("chapterId")),
                firstText(payload.get("topic_id"), payload.get("topicId")),
                conceptId,
                conceptName,
                normalizeOptional(command.graphRunId()),
                normalizeOptional(command.hashKey()),
                payload,
                clock.instant(),
                null
        );
    }

    private List<MasteryEvaluationBatch> groupedMasteryEvaluationBatches(
            List<LearningEvent> pending,
            List<String> consumedEventIds,
            int maxEventsPerBatch
    ) {
        Map<BatchKey, List<LearningEvent>> grouped = new LinkedHashMap<>();
        for (LearningEvent event : pending == null ? List.<LearningEvent>of() : pending) {
            if (!shouldTriggerMasteryEvaluation(event)) {
                consumedEventIds.add(event.id());
                continue;
            }
            BatchKey key = new BatchKey(
                    event.userId(),
                    firstText(event.payload().get("session_id"), event.payload().get("sessionId"), "mastery-" + event.userId()),
                    event.subjectId()
            );
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(event);
        }
        List<MasteryEvaluationBatch> batches = new ArrayList<>();
        grouped.forEach((key, events) -> {
            int boundedBatchSize = Math.max(1, maxEventsPerBatch);
            for (int start = 0; start < events.size(); start += boundedBatchSize) {
                List<LearningEvent> batchEvents = List.copyOf(events.subList(start, Math.min(start + boundedBatchSize, events.size())));
                String eventSeed = String.join("|", batchEvents.stream().map(LearningEvent::id).sorted().toList());
                String clientRequestId = "scheduled-mastery:" + sha256(key.userId() + "\0" + key.subjectId() + "\0" + eventSeed).substring(0, 32);
                batches.add(new MasteryEvaluationBatch(
                        key.userId(),
                        key.sessionId(),
                        key.subjectId(),
                        "根据近期学习事件评估掌握度",
                        clientRequestId,
                        batchEvents
                ));
            }
        });
        return batches;
    }

    private boolean shouldTriggerMasteryEvaluation(LearningEvent event) {
        if (event == null || event.id().isBlank() || event.userId().isBlank()) {
            return false;
        }
        String type = event.eventType().toLowerCase(Locale.ROOT);
        if (type.contains("mastery") || Contracts.LearningEventTypes.NEXT_STEP_RECOMMENDED.equals(type) || isAttemptEvent(event)) {
            return false;
        }
        return !event.knowledgePoint().isBlank()
                || !firstText(event.payload().get("knowledge_point"), event.payload().get("concept_id"), event.payload().get("topic")).isBlank();
    }

    private UserMemory nextMemory(UserMemory current, LearningEvent event, Instant now) {
        List<String> recentTopics = prependDistinct(current.recentTopics(), event.knowledgePoint(), MAX_MEMORY_ITEMS);
        List<String> weakPoints = current.weakPoints();
        Map<String, Integer> errorCount = new LinkedHashMap<>(current.errorCount());
        if (isWrongAttempt(event)) {
            weakPoints = prependDistinct(weakPoints, event.knowledgePoint(), MAX_MEMORY_ITEMS);
            errorCount.put(event.knowledgePoint(), errorCount.getOrDefault(event.knowledgePoint(), 0) + 1);
        }
        for (String weakPoint : stringList(event.payload().get("weak_points"))) {
            weakPoints = prependDistinct(weakPoints, weakPoint, MAX_MEMORY_ITEMS);
        }
        String lastSession = firstText(event.payload().get("session_id"), event.payload().get("sessionId"), current.lastSession());
        return new UserMemory(event.userId(), weakPoints, errorCount, recentTopics, lastSession, now);
    }

    private boolean isAttemptEvent(LearningEvent event) {
        String type = event.eventType().toLowerCase(Locale.ROOT);
        return type.contains("attempt")
                || type.contains("practice")
                || event.payload().containsKey("is_correct")
                || event.payload().containsKey("selected_option");
    }

    private boolean isMasteryUpdateEvent(LearningEvent event) {
        return Contracts.LearningEventTypes.MASTERY_UPDATED.equals(event.eventType());
    }

    private boolean isWrongAttempt(LearningEvent event) {
        return isAttemptEvent(event) && !isCorrect(event.payload());
    }

    private boolean isCorrect(Map<String, Object> payload) {
        Object value = payload.get("is_correct");
        if (value == null) {
            value = payload.get("correct");
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.doubleValue() != 0.0;
        }
        String normalized = normalizeOptional(value).toLowerCase(Locale.ROOT);
        if (TRUE_VALUES.contains(normalized)) {
            return true;
        }
        if (FALSE_VALUES.contains(normalized)) {
            return false;
        }
        return false;
    }

    private Double explicitMasteryScore(Map<String, Object> payload) {
        Object value = payload.get("mastery_score");
        if (value == null) {
            value = payload.get("p_mastery");
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            String text = String.valueOf(value == null ? "" : value).trim();
            return text.isBlank() ? null : Double.parseDouble(text);
        } catch (NumberFormatException exc) {
            return null;
        }
    }

    private List<LearningCenterSubject> buildLearningCenterSubjects(List<MasterySnapshot> snapshots) {
        Map<String, List<MasterySnapshot>> bySubject = new LinkedHashMap<>();
        for (MasterySnapshot snapshot : snapshots) {
            bySubject.computeIfAbsent(snapshot.subjectId(), ignored -> new ArrayList<>()).add(snapshot);
        }
        List<LearningCenterSubject> subjects = new ArrayList<>();
        bySubject.forEach((subjectId, subjectSnapshots) -> subjects.add(subjectNode(subjectId, subjectSnapshots)));
        return subjects;
    }

    private LearningCenterSubject subjectNode(String subjectId, List<MasterySnapshot> snapshots) {
        List<LearningCenterConcept> concepts = snapshots.stream()
                .sorted(Comparator.comparing(MasterySnapshot::masteryScore).thenComparing(MasterySnapshot::updatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(this::conceptNode)
                .toList();
        LearningCenterAggregate aggregate = aggregateNode(snapshots);
        LearningCenterTopic topic = new LearningCenterTopic(
                aggregate.attemptCount(),
                "",
                concepts,
                aggregate.correctCount(),
                aggregate.coverageRatio(),
                aggregate.masteryScore(),
                aggregate.statusCounts(),
                subjectId,
                aggregate.testedCount(),
                aggregate.testedRatio(),
                "",
                "综合",
                aggregate.untestedCount(),
                aggregate.updatedAt(),
                aggregate.weakCount(),
                aggregate.wrongCount()
        );
        LearningCenterChapter chapter = new LearningCenterChapter(
                aggregate.attemptCount(),
                "",
                "综合",
                aggregate.correctCount(),
                aggregate.coverageRatio(),
                aggregate.masteryScore(),
                aggregate.statusCounts(),
                subjectId,
                aggregate.testedCount(),
                aggregate.testedRatio(),
                List.of(topic),
                aggregate.untestedCount(),
                aggregate.updatedAt(),
                aggregate.weakCount(),
                aggregate.wrongCount()
        );
        return new LearningCenterSubject(
                aggregate.attemptCount(),
                List.of(chapter),
                aggregate.correctCount(),
                aggregate.coverageRatio(),
                aggregate.masteryScore(),
                aggregate.statusCounts(),
                subjectId,
                subjectId,
                aggregate.testedCount(),
                aggregate.testedRatio(),
                aggregate.untestedCount(),
                aggregate.updatedAt(),
                aggregate.weakCount(),
                aggregate.wrongCount()
        );
    }

    private LearningCenterAggregate aggregateNode(List<MasterySnapshot> snapshots) {
        LearningCenterStatusCounts statusCounts = statusCounts(snapshots);
        int attemptCount = snapshots.stream().mapToInt(MasterySnapshot::attemptCount).sum();
        int correctCount = snapshots.stream().mapToInt(MasterySnapshot::correctCount).sum();
        int wrongCount = snapshots.stream().mapToInt(MasterySnapshot::wrongCount).sum();
        int testedCount = (int) snapshots.stream().filter(snapshot -> snapshot.attemptCount() > 0).count();
        int untestedCount = Math.max(0, snapshots.size() - testedCount);
        return new LearningCenterAggregate(
                attemptCount,
                correctCount,
                snapshots.isEmpty() ? 0.0 : 1.0,
                averageScore(snapshots),
                statusCounts,
                testedCount,
                snapshots.isEmpty() ? 0.0 : (double) testedCount / snapshots.size(),
                untestedCount,
                latestUpdatedAt(snapshots),
                statusCounts.weak(),
                wrongCount
        );
    }

    private LearningCenterConcept conceptNode(MasterySnapshot snapshot) {
        String status = learningCenterStatus(snapshot.masteryLevel());
        return new LearningCenterConcept(
                List.of(),
                snapshot.attemptCount(),
                snapshot.chapterId(),
                snapshot.conceptId().isBlank() ? snapshot.knowledgePoint() : snapshot.conceptId(),
                snapshot.conceptName().isBlank() ? snapshot.knowledgePoint() : snapshot.conceptName(),
                snapshot.correctCount(),
                snapshot.exposureCount() > 0 || snapshot.attemptCount() > 0 ? 1.0 : 0.0,
                Contracts.LearningCenterExamFrequencies.MEDIUM,
                Contracts.LearningCenterImportanceLevels.MEDIUM,
                iso(snapshot.lastPracticedAt()),
                snapshot.masteryScore(),
                pMastery(snapshot.masteryScore()),
                List.of(),
                snapshot.attemptCount(),
                status,
                statusCountsForLevel(status),
                snapshot.subjectId(),
                snapshot.attemptCount() > 0
                        ? Contracts.LearningCenterTestStatuses.TESTED
                        : Contracts.LearningCenterTestStatuses.UNTESTED,
                snapshot.attemptCount() > 0,
                snapshot.topicId(),
                iso(snapshot.updatedAt()),
                Contracts.LearningCenterStatuses.WEAK.equals(status) ? 1 : 0,
                snapshot.wrongCount()
        );
    }

    private LearningCenterNextMove nextMove(List<MasterySnapshot> snapshots) {
        return snapshots.stream()
                .filter(snapshot -> !Contracts.LearningCenterStatuses.MASTERED.equals(learningCenterStatus(snapshot.masteryLevel())))
                .min(Comparator.comparing(MasterySnapshot::masteryScore))
                .map(snapshot -> {
                    String status = learningCenterStatus(snapshot.masteryLevel());
                    String action = Contracts.LearningCenterStatuses.WEAK.equals(status)
                            ? Contracts.LearningCenterNextMoveActions.REVIEW_WEAK
                            : Contracts.LearningCenterNextMoveActions.PRACTICE_LEARNING;
                    return new LearningCenterNextMove(
                            action,
                            snapshot.chapterId(),
                            "",
                            snapshot.conceptId().isBlank() ? snapshot.knowledgePoint() : snapshot.conceptId(),
                            snapshot.conceptName().isBlank() ? snapshot.knowledgePoint() : snapshot.conceptName(),
                            pMastery(snapshot.masteryScore()),
                            "优先复习掌握度较低的知识点",
                            action,
                            status,
                            snapshot.subjectId(),
                            snapshot.subjectId(),
                            snapshot.topicId(),
                            ""
                    );
                })
                .orElseGet(() -> new LearningCenterNextMove(
                        Contracts.LearningCenterNextMoveActions.NONE,
                        "",
                        "",
                        "",
                        "",
                        null,
                        "",
                        Contracts.LearningCenterNextMoveRecommendedActions.NONE,
                        null,
                        "",
                        "",
                        "",
                        ""
                ));
    }

    private KnowledgeMasteryItem toKnowledgeMasteryItem(MasterySnapshot snapshot) {
        return new KnowledgeMasteryItem(
                snapshot.userId(),
                snapshot.subjectId(),
                snapshot.knowledgePoint(),
                snapshot.chapterId(),
                snapshot.topicId(),
                snapshot.conceptId(),
                snapshot.conceptName(),
                snapshot.conceptMappingStatus(),
                snapshot.exposureCount(),
                snapshot.attemptCount(),
                snapshot.correctCount(),
                snapshot.wrongCount(),
                snapshot.masteryScore(),
                knowledgeMasteryLevel(snapshot.masteryLevel()),
                iso(snapshot.lastSeenAt()),
                iso(snapshot.lastPracticedAt()),
                iso(snapshot.updatedAt())
        );
    }

    private String requireUser(String authenticatedUserId, String requestUserId) {
        String authenticated = normalizeOptional(authenticatedUserId);
        String requested = normalizeOptional(requestUserId);
        if (authenticated.isBlank()) {
            throw MasteryApplicationException.unauthorized("需要登录后访问学习数据");
        }
        if (!authenticated.equals(requested)) {
            throw MasteryApplicationException.forbidden("不能访问其他用户的学习数据");
        }
        return requested;
    }

    private int boundedLimit(int limit) {
        return Math.max(1, Math.min(limit <= 0 ? 50 : limit, 100));
    }

    private LearningCenterStatusCounts statusCounts(List<MasterySnapshot> snapshots) {
        Map<String, Integer> counts = statusCountMap();
        for (MasterySnapshot snapshot : snapshots) {
            String status = learningCenterStatus(snapshot.masteryLevel());
            counts.put(status, counts.getOrDefault(status, 0) + 1);
        }
        return new LearningCenterStatusCounts(
                counts.getOrDefault(Contracts.LearningCenterStatuses.UNSTARTED, 0),
                counts.getOrDefault(Contracts.LearningCenterStatuses.WEAK, 0),
                counts.getOrDefault(Contracts.LearningCenterStatuses.LEARNING, 0),
                counts.getOrDefault(Contracts.LearningCenterStatuses.MASTERED, 0)
        );
    }

    private LearningCenterStatusCounts statusCountsForLevel(String masteryLevel) {
        Map<String, Integer> counts = statusCountMap();
        String status = learningCenterStatus(masteryLevel);
        counts.put(status, counts.getOrDefault(status, 0) + 1);
        return new LearningCenterStatusCounts(
                counts.getOrDefault(Contracts.LearningCenterStatuses.UNSTARTED, 0),
                counts.getOrDefault(Contracts.LearningCenterStatuses.WEAK, 0),
                counts.getOrDefault(Contracts.LearningCenterStatuses.LEARNING, 0),
                counts.getOrDefault(Contracts.LearningCenterStatuses.MASTERED, 0)
        );
    }

    private Map<String, Integer> statusCountMap() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put(Contracts.LearningCenterStatuses.UNSTARTED, 0);
        counts.put(Contracts.LearningCenterStatuses.WEAK, 0);
        counts.put(Contracts.LearningCenterStatuses.LEARNING, 0);
        counts.put(Contracts.LearningCenterStatuses.MASTERED, 0);
        return counts;
    }

    private String learningCenterStatus(String masteryLevel) {
        if (Contracts.LearningCenterStatuses.ALL.contains(masteryLevel)) {
            return masteryLevel;
        }
        return Contracts.LearningCenterStatuses.WEAK;
    }

    private String knowledgeMasteryLevel(String masteryLevel) {
        if (Contracts.KnowledgeMasteryLevels.ALL.contains(masteryLevel)) {
            return masteryLevel;
        }
        return Contracts.KnowledgeMasteryLevels.WEAK;
    }

    private double averageScore(List<MasterySnapshot> snapshots) {
        if (snapshots.isEmpty()) {
            return 0.0;
        }
        double total = snapshots.stream().mapToDouble(MasterySnapshot::masteryScore).sum();
        return Math.round((total / snapshots.size()) * 100.0) / 100.0;
    }

    private double pMastery(double masteryScore) {
        return Math.round((masteryScore / 100.0) * 10000.0) / 10000.0;
    }

    private String latestUpdatedAt(List<MasterySnapshot> snapshots) {
        return snapshots.stream()
                .map(MasterySnapshot::updatedAt)
                .filter(instant -> instant != null)
                .max(Comparator.naturalOrder())
                .map(this::iso)
                .orElse("");
    }

    private List<String> prependDistinct(List<String> current, String next, int maxItems) {
        String normalized = normalizeOptional(next);
        if (normalized.isBlank()) {
            return current == null ? List.of() : List.copyOf(current);
        }
        LinkedHashSet<String> values = new LinkedHashSet<>();
        values.add(normalized);
        if (current != null) {
            current.stream().map(this::normalizeOptional).filter(value -> !value.isBlank()).forEach(values::add);
        }
        return values.stream().limit(maxItems).toList();
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(this::normalizeOptional).filter(item -> !item.isBlank()).toList();
        }
        String single = normalizeOptional(value);
        return single.isBlank() ? List.of() : List.of(single);
    }

    private String normalizeSubjectId(String value) {
        String normalized = normalizeOptional(value);
        return normalized.isBlank() ? DEFAULT_SUBJECT_ID : normalized;
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            String text = normalizeOptional(value);
            if (!text.isBlank()) {
                return text;
            }
        }
        return "";
    }

    private String normalizeOptional(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String canonicalEventType(Object value) {
        String normalized = normalizeOptional(value)
                .replaceAll("(?<!^)(?=[A-Z])", "_")
                .toLowerCase(Locale.ROOT)
                .replace('.', '_')
                .replace('-', '_')
                .replace(' ', '_');
        if (normalized.isBlank()) {
            return "";
        }
        String alias = LEARNING_EVENT_TYPE_ALIASES.get(normalized);
        if (alias != null) {
            return alias;
        }
        return Contracts.LearningEventTypes.ALL.contains(normalized) ? normalized : "";
    }

    private String snapshotId(String userId, String subjectId, String knowledgePoint) {
        return "snapshot_" + sha256(userId + "\0" + subjectId + "\0" + knowledgePoint).substring(0, 24);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 is required", exc);
        }
    }

    private String iso(Instant instant) {
        return instant == null ? "" : instant.toString();
    }

    public record LearningEventCommand(
            String id,
            String eventType,
            String userId,
            String subjectId,
            String conceptId,
            String graphRunId,
            String hashKey,
            Map<String, Object> payload
    ) {
    }

    public record AppendEventsResult(int accepted, int inserted, int duplicates) {
    }

    public record MasteryEvaluationTriggerResult(
            int scannedEvents,
            int triggeredBatches,
            int triggeredEvents,
            int failedBatches,
            int consumedEvents
    ) {
    }

    public record MemoryView(
            List<String> weakPoints,
            Map<String, Integer> errorCount,
            List<String> recentTopics,
            String lastSession
    ) {
    }

    public record KnowledgeMasteryResult(String userId, String subjectId, List<KnowledgeMasteryItem> items) {
    }

    public record KnowledgeMasteryItem(
            String userId,
            String subjectId,
            String knowledgePoint,
            String chapterId,
            String topicId,
            String conceptId,
            String conceptName,
            String conceptMappingStatus,
            int exposureCount,
            int attemptCount,
            int correctCount,
            int wrongCount,
            double masteryScore,
            String masteryLevel,
            String lastSeenAt,
            String lastPracticedAt,
            String updatedAt
    ) {
    }

    public record LearningCenterResult(
            String factsSource,
            String generatedAt,
            LearningCenterNextMove nextMove,
            String subjectId,
            List<LearningCenterSubject> subjects,
            String userId
    ) {
    }

    public record LearningCenterSubject(
            int attemptCount,
            List<LearningCenterChapter> chapters,
            int correctCount,
            double coverageRatio,
            double masteryScore,
            LearningCenterStatusCounts statusCounts,
            String subjectId,
            String subjectName,
            int testedCount,
            double testedRatio,
            int untestedCount,
            String updatedAt,
            int weakCount,
            int wrongCount
    ) {
    }

    public record LearningCenterChapter(
            int attemptCount,
            String chapterId,
            String chapterName,
            int correctCount,
            double coverageRatio,
            double masteryScore,
            LearningCenterStatusCounts statusCounts,
            String subjectId,
            int testedCount,
            double testedRatio,
            List<LearningCenterTopic> topics,
            int untestedCount,
            String updatedAt,
            int weakCount,
            int wrongCount
    ) {
    }

    public record LearningCenterTopic(
            int attemptCount,
            String chapterId,
            List<LearningCenterConcept> concepts,
            int correctCount,
            double coverageRatio,
            double masteryScore,
            LearningCenterStatusCounts statusCounts,
            String subjectId,
            int testedCount,
            double testedRatio,
            String topicId,
            String topicName,
            int untestedCount,
            String updatedAt,
            int weakCount,
            int wrongCount
    ) {
    }

    public record LearningCenterConcept(
            List<String> aliases,
            int attemptCount,
            String chapterId,
            String conceptId,
            String conceptName,
            int correctCount,
            double coverageRatio,
            String examFrequency,
            String importance,
            String lastPracticedAt,
            double masteryScore,
            double pMastery,
            List<String> prerequisites,
            int questionCount,
            String status,
            LearningCenterStatusCounts statusCounts,
            String subjectId,
            String testStatus,
            boolean tested,
            String topicId,
            String updatedAt,
            int weakCount,
            int wrongCount
    ) {
    }

    public record LearningCenterNextMove(
            String action,
            String chapterId,
            String chapterName,
            String conceptId,
            String conceptName,
            Double pMastery,
            String reason,
            String recommendedAction,
            String status,
            String subjectId,
            String subjectName,
            String topicId,
            String topicName
    ) {
    }

    public record LearningCenterStatusCounts(int unstarted, int weak, int learning, int mastered) {
    }

    private record LearningCenterAggregate(
            int attemptCount,
            int correctCount,
            double coverageRatio,
            double masteryScore,
            LearningCenterStatusCounts statusCounts,
            int testedCount,
            double testedRatio,
            int untestedCount,
            String updatedAt,
            int weakCount,
            int wrongCount
    ) {
    }

    private record BatchKey(String userId, String sessionId, String subjectId) {
    }
}
