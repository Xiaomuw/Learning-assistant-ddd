package com.learningassistant.practice.domain;

import java.util.Optional;

public interface PracticePackRepository {
    PracticePack save(PracticePack pack);

    Optional<PracticePack> findByUserIdAndClientRequestId(String userId, String clientRequestId);

    Optional<PracticePack> findLatestByUserId(String userId);

    Optional<PracticePack> findLatestByUserIdAndSubjectId(String userId, String subjectId);
}
