package com.learningassistant.mastery.domain;

import java.time.Instant;

public record MasterySnapshot(
        String id,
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
        Instant lastSeenAt,
        Instant lastPracticedAt,
        Instant updatedAt
) {
    public static MasterySnapshot empty(
            String id,
            String userId,
            String subjectId,
            String knowledgePoint,
            String chapterId,
            String topicId,
            String conceptId,
            String conceptName,
            Instant now
    ) {
        return new MasterySnapshot(
                id,
                userId,
                subjectId,
                knowledgePoint,
                chapterId,
                topicId,
                conceptId,
                conceptName,
                conceptId.isBlank() ? "" : "provided",
                0,
                0,
                0,
                0,
                0.0,
                "weak",
                null,
                null,
                now
        );
    }

    public MasterySnapshot recordExposure(Instant now) {
        return recalculate(
                exposureCount + 1,
                attemptCount,
                correctCount,
                wrongCount,
                null,
                now,
                lastPraticedAtOrNull(),
                now
        );
    }

    public MasterySnapshot recordAttempt(boolean correct, Double explicitMasteryScore, Instant now) {
        return recalculate(
                exposureCount,
                attemptCount + 1,
                correct ? correctCount + 1 : correctCount,
                correct ? wrongCount : wrongCount + 1,
                explicitMasteryScore,
                lastSeenAt == null ? now : lastSeenAt,
                now,
                now
        );
    }

    public MasterySnapshot recordMasteryUpdate(Double explicitMasteryScore, Instant now) {
        double nextScore = explicitMasteryScore == null ? masteryScore : clampScore(explicitMasteryScore);
        return new MasterySnapshot(
                id,
                userId,
                subjectId,
                knowledgePoint,
                chapterId,
                topicId,
                conceptId,
                conceptName,
                conceptMappingStatus,
                exposureCount,
                attemptCount,
                correctCount,
                wrongCount,
                nextScore,
                masteryLevel(nextScore),
                lastSeenAt == null ? now : lastSeenAt,
                lastPracticedAt,
                now
        );
    }

    public MasterySnapshot withMetadata(String nextChapterId, String nextTopicId, String nextConceptId, String nextConceptName) {
        String resolvedChapterId = firstNonBlank(chapterId, nextChapterId);
        String resolvedTopicId = firstNonBlank(topicId, nextTopicId);
        String resolvedConceptId = firstNonBlank(conceptId, nextConceptId);
        String resolvedConceptName = firstNonBlank(conceptName, nextConceptName);
        String resolvedMappingStatus = conceptMappingStatus.isBlank() && !resolvedConceptId.isBlank()
                ? "provided"
                : conceptMappingStatus;
        if (resolvedChapterId.equals(chapterId)
                && resolvedTopicId.equals(topicId)
                && resolvedConceptId.equals(conceptId)
                && resolvedConceptName.equals(conceptName)
                && resolvedMappingStatus.equals(conceptMappingStatus)) {
            return this;
        }
        return new MasterySnapshot(
                id,
                userId,
                subjectId,
                knowledgePoint,
                resolvedChapterId,
                resolvedTopicId,
                resolvedConceptId,
                resolvedConceptName,
                resolvedMappingStatus,
                exposureCount,
                attemptCount,
                correctCount,
                wrongCount,
                masteryScore,
                masteryLevel,
                lastSeenAt,
                lastPracticedAt,
                updatedAt
        );
    }

    private MasterySnapshot recalculate(
            int nextExposureCount,
            int nextAttemptCount,
            int nextCorrectCount,
            int nextWrongCount,
            Double explicitMasteryScore,
            Instant nextLastSeenAt,
            Instant nextLastPracticedAt,
            Instant nextUpdatedAt
    ) {
        double nextScore = explicitMasteryScore == null
                ? computeScore(nextExposureCount, nextAttemptCount, nextCorrectCount, nextWrongCount)
                : clampScore(explicitMasteryScore);
        return new MasterySnapshot(
                id,
                userId,
                subjectId,
                knowledgePoint,
                chapterId,
                topicId,
                conceptId,
                conceptName,
                conceptMappingStatus,
                nextExposureCount,
                nextAttemptCount,
                nextCorrectCount,
                nextWrongCount,
                nextScore,
                masteryLevel(nextScore),
                nextLastSeenAt,
                nextLastPracticedAt,
                nextUpdatedAt
        );
    }

    private Instant lastPraticedAtOrNull() {
        return lastPracticedAt;
    }

    private static String firstNonBlank(String current, String next) {
        String normalizedCurrent = current == null ? "" : current.trim();
        if (!normalizedCurrent.isBlank()) {
            return normalizedCurrent;
        }
        return next == null ? "" : next.trim();
    }

    private static double computeScore(int exposureCount, int attemptCount, int correctCount, int wrongCount) {
        double correctRate = attemptCount > 0 ? (double) correctCount / (double) attemptCount : 0.0;
        double exposureBonus = Math.min(exposureCount, 5) / 5.0;
        double wrongPenalty = Math.min(wrongCount, 5) / 5.0;
        return Math.round(clampScore(correctRate * 70 + exposureBonus * 20 - wrongPenalty * 10) * 100.0) / 100.0;
    }

    private static double clampScore(double value) {
        double normalized = value <= 1.0 ? value * 100.0 : value;
        return Math.max(0.0, Math.min(100.0, normalized));
    }

    private static String masteryLevel(double score) {
        if (score >= 80.0) {
            return "mastered";
        }
        if (score >= 50.0) {
            return "learning";
        }
        return "weak";
    }
}
