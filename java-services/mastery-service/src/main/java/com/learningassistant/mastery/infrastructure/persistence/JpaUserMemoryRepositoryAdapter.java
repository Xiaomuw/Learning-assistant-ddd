package com.learningassistant.mastery.infrastructure.persistence;

import com.learningassistant.mastery.domain.UserMemory;
import com.learningassistant.mastery.domain.UserMemoryRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaUserMemoryRepositoryAdapter implements UserMemoryRepository {
    private final JpaUserMemorySpringRepository springRepository;

    public JpaUserMemoryRepositoryAdapter(JpaUserMemorySpringRepository springRepository) {
        this.springRepository = springRepository;
    }

    @Override
    public Optional<UserMemory> findByUserId(String userId) {
        return springRepository.findById(userId).map(JpaUserMemoryEntity::toDomain);
    }

    @Override
    public UserMemory save(UserMemory memory) {
        return springRepository.saveAndFlush(JpaUserMemoryEntity.fromDomain(memory)).toDomain();
    }
}
