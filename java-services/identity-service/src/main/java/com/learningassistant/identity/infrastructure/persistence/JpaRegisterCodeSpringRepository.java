package com.learningassistant.identity.infrastructure.persistence;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaRegisterCodeSpringRepository extends JpaRepository<JpaRegisterCodeEntity, String> {
    Optional<JpaRegisterCodeEntity> findTopByEmailAndConsumedAtIsNullOrderByCreatedAtDesc(String email);
}
