package com.learningassistant.mastery.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaMasterySnapshotSpringRepository extends JpaRepository<JpaMasterySnapshotEntity, String> {
    Optional<JpaMasterySnapshotEntity> findByUserIdAndSubjectIdAndKnowledgePoint(
            String userId,
            String subjectId,
            String knowledgePoint
    );

    List<JpaMasterySnapshotEntity> findByUserIdOrderByMasteryScoreAscUpdatedAtDesc(String userId);

    List<JpaMasterySnapshotEntity> findByUserIdAndSubjectIdOrderByMasteryScoreAscUpdatedAtDesc(String userId, String subjectId);
}
