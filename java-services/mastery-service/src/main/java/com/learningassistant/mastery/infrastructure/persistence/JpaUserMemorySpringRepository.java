package com.learningassistant.mastery.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

interface JpaUserMemorySpringRepository extends JpaRepository<JpaUserMemoryEntity, String> {
}
