package com.learningassistant.mastery.domain;

import java.util.List;
import java.util.Optional;

public interface MasterySnapshotRepository {
    Optional<MasterySnapshot> findByKey(String userId, String subjectId, String knowledgePoint);

    MasterySnapshot save(MasterySnapshot snapshot);

    List<MasterySnapshot> listByUserId(String userId, String subjectId, int limit);
}
