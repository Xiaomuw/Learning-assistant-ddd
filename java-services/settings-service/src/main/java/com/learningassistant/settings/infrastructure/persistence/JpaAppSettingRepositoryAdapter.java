package com.learningassistant.settings.infrastructure.persistence;

import com.learningassistant.settings.domain.AppSetting;
import com.learningassistant.settings.domain.AppSettingRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaAppSettingRepositoryAdapter implements AppSettingRepository {
    private final JpaAppSettingSpringRepository springRepository;

    public JpaAppSettingRepositoryAdapter(JpaAppSettingSpringRepository springRepository) {
        this.springRepository = springRepository;
    }

    @Override
    public Optional<AppSetting> findByKey(String key) {
        return springRepository.findById(key).map(JpaAppSettingEntity::toDomain);
    }

    @Override
    public AppSetting save(String key, String value) {
        JpaAppSettingEntity entity = springRepository.findById(key).orElseGet(() -> JpaAppSettingEntity.fromValue(key, value));
        entity.updateValue(value);
        return springRepository.saveAndFlush(entity).toDomain();
    }
}
