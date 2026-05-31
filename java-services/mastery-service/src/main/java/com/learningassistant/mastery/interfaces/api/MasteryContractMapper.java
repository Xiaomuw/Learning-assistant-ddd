package com.learningassistant.mastery.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.contracts.generated.Contracts.KnowledgeMasteryItem;
import com.learningassistant.contracts.generated.Contracts.KnowledgeMasteryResponse;
import com.learningassistant.contracts.generated.Contracts.LearningCenterChapter;
import com.learningassistant.contracts.generated.Contracts.LearningCenterConcept;
import com.learningassistant.contracts.generated.Contracts.LearningCenterNextMove;
import com.learningassistant.contracts.generated.Contracts.LearningCenterResponse;
import com.learningassistant.contracts.generated.Contracts.LearningCenterStatusCounts;
import com.learningassistant.contracts.generated.Contracts.LearningCenterSubject;
import com.learningassistant.contracts.generated.Contracts.LearningCenterTopic;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationTriggerResponse;
import com.learningassistant.contracts.generated.Contracts.Memory;
import com.learningassistant.mastery.application.MasteryApplicationService;

final class MasteryContractMapper {
    private MasteryContractMapper() {
    }

    static Memory memory(MasteryApplicationService.MemoryView result) {
        return new Memory(
                result.errorCount(),
                result.lastSession(),
                result.recentTopics(),
                result.weakPoints()
        );
    }

    static KnowledgeMasteryResponse knowledgeMastery(MasteryApplicationService.KnowledgeMasteryResult result) {
        return new KnowledgeMasteryResponse(
                result.items().stream().map(MasteryContractMapper::knowledgeMasteryItem).toList(),
                result.subjectId(),
                result.userId()
        );
    }

    static LearningCenterResponse learningCenter(MasteryApplicationService.LearningCenterResult result) {
        return new LearningCenterResponse(
                result.factsSource(),
                result.generatedAt(),
                learningCenterNextMove(result.nextMove()),
                result.subjectId(),
                result.subjects().stream().map(MasteryContractMapper::learningCenterSubject).toList(),
                result.userId()
        );
    }

    static AppendLearningEventsResponse appendLearningEvents(MasteryApplicationService.AppendEventsResult result) {
        return new AppendLearningEventsResponse(
                result.accepted(),
                result.duplicates(),
                result.inserted()
        );
    }

    static MasteryEvaluationTriggerResponse trigger(MasteryApplicationService.MasteryEvaluationTriggerResult result) {
        return new MasteryEvaluationTriggerResponse(
                result.consumedEvents(),
                result.failedBatches(),
                result.scannedEvents(),
                result.triggeredBatches(),
                result.triggeredEvents()
        );
    }

    private static KnowledgeMasteryItem knowledgeMasteryItem(MasteryApplicationService.KnowledgeMasteryItem item) {
        return new KnowledgeMasteryItem(
                item.attemptCount(),
                item.chapterId(),
                item.conceptId(),
                item.conceptMappingStatus(),
                item.conceptName(),
                item.correctCount(),
                item.exposureCount(),
                item.knowledgePoint(),
                item.lastPracticedAt(),
                item.lastSeenAt(),
                item.masteryLevel(),
                item.masteryScore(),
                item.subjectId(),
                item.topicId(),
                item.updatedAt(),
                item.userId(),
                item.wrongCount()
        );
    }

    private static LearningCenterSubject learningCenterSubject(MasteryApplicationService.LearningCenterSubject item) {
        return new LearningCenterSubject(
                item.attemptCount(),
                item.chapters().stream().map(MasteryContractMapper::learningCenterChapter).toList(),
                item.correctCount(),
                item.coverageRatio(),
                item.masteryScore(),
                learningCenterStatusCounts(item.statusCounts()),
                item.subjectId(),
                item.subjectName(),
                item.testedCount(),
                item.testedRatio(),
                item.untestedCount(),
                item.updatedAt(),
                item.weakCount(),
                item.wrongCount()
        );
    }

    private static LearningCenterChapter learningCenterChapter(MasteryApplicationService.LearningCenterChapter item) {
        return new LearningCenterChapter(
                item.attemptCount(),
                item.chapterId(),
                item.chapterName(),
                item.correctCount(),
                item.coverageRatio(),
                item.masteryScore(),
                learningCenterStatusCounts(item.statusCounts()),
                item.subjectId(),
                item.testedCount(),
                item.testedRatio(),
                item.topics().stream().map(MasteryContractMapper::learningCenterTopic).toList(),
                item.untestedCount(),
                item.updatedAt(),
                item.weakCount(),
                item.wrongCount()
        );
    }

    private static LearningCenterTopic learningCenterTopic(MasteryApplicationService.LearningCenterTopic item) {
        return new LearningCenterTopic(
                item.attemptCount(),
                item.chapterId(),
                item.concepts().stream().map(MasteryContractMapper::learningCenterConcept).toList(),
                item.correctCount(),
                item.coverageRatio(),
                item.masteryScore(),
                learningCenterStatusCounts(item.statusCounts()),
                item.subjectId(),
                item.testedCount(),
                item.testedRatio(),
                item.topicId(),
                item.topicName(),
                item.untestedCount(),
                item.updatedAt(),
                item.weakCount(),
                item.wrongCount()
        );
    }

    private static LearningCenterConcept learningCenterConcept(MasteryApplicationService.LearningCenterConcept item) {
        return new LearningCenterConcept(
                item.aliases(),
                item.attemptCount(),
                item.chapterId(),
                item.conceptId(),
                item.conceptName(),
                item.correctCount(),
                item.coverageRatio(),
                item.examFrequency(),
                item.importance(),
                item.lastPracticedAt(),
                item.masteryScore(),
                item.pMastery(),
                item.prerequisites(),
                item.questionCount(),
                item.status(),
                learningCenterStatusCounts(item.statusCounts()),
                item.subjectId(),
                item.testStatus(),
                item.tested(),
                item.topicId(),
                item.updatedAt(),
                item.weakCount(),
                item.wrongCount()
        );
    }

    private static LearningCenterNextMove learningCenterNextMove(MasteryApplicationService.LearningCenterNextMove item) {
        return new LearningCenterNextMove(
                item.action(),
                item.chapterId(),
                item.chapterName(),
                item.conceptId(),
                item.conceptName(),
                item.pMastery(),
                item.reason(),
                item.recommendedAction(),
                item.status(),
                item.subjectId(),
                item.subjectName(),
                item.topicId(),
                item.topicName()
        );
    }

    private static LearningCenterStatusCounts learningCenterStatusCounts(MasteryApplicationService.LearningCenterStatusCounts item) {
        return new LearningCenterStatusCounts(
                item.learning(),
                item.mastered(),
                item.unstarted(),
                item.weak()
        );
    }
}
