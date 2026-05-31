package com.learningassistant.mastery.infrastructure.persistence;

import com.learningassistant.mastery.domain.MasterySnapshot;
import com.learningassistant.mastery.domain.MasterySnapshotRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaMasterySnapshotRepositoryAdapter implements MasterySnapshotRepository {
    private final JpaMasterySnapshotSpringRepository springRepository;

    public JpaMasterySnapshotRepositoryAdapter(JpaMasterySnapshotSpringRepository springRepository) {
        this.springRepository = springRepository;
    }

    @Override
    public Optional<MasterySnapshot> findByKey(String userId, String subjectId, String knowledgePoint) {
        return springRepository.findByUserIdAndSubjectIdAndKnowledgePoint(userId, subjectId, knowledgePoint)
                .map(JpaMasterySnapshotEntity::toDomain);
    }

    @Override
    public MasterySnapshot save(MasterySnapshot snapshot) {
        return springRepository.saveAndFlush(JpaMasterySnapshotEntity.fromDomain(snapshot)).toDomain();
    }

    @Override
    public List<MasterySnapshot> listByUserId(String userId, String subjectId, int limit) {
        List<JpaMasterySnapshotEntity> rows = subjectId == null || subjectId.isBlank()
                ? springRepository.findByUserIdOrderByMasteryScoreAscUpdatedAtDesc(userId)
                : springRepository.findByUserIdAndSubjectIdOrderByMasteryScoreAscUpdatedAtDesc(userId, subjectId);
        return rows.stream().limit(Math.max(1, limit)).map(JpaMasterySnapshotEntity::toDomain).toList();
    }
}
