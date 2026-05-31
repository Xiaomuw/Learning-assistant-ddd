package com.learningassistant.settings.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

interface JpaAppSettingSpringRepository extends JpaRepository<JpaAppSettingEntity, String> {
}
