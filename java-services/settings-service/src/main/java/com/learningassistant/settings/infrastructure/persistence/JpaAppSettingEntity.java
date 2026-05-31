package com.learningassistant.settings.infrastructure.persistence;

import com.learningassistant.settings.domain.AppSetting;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "settings_app_settings")
public class JpaAppSettingEntity {
    @Id
    @Column(name = "setting_key", nullable = false, length = 120)
    private String key;

    @Column(name = "setting_value", nullable = false)
    private String value;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    static JpaAppSettingEntity fromValue(String key, String value) {
        JpaAppSettingEntity entity = new JpaAppSettingEntity();
        entity.key = key;
        entity.value = value;
        entity.updatedAt = Instant.now();
        return entity;
    }

    void updateValue(String value) {
        this.value = value;
        this.updatedAt = Instant.now();
    }

    @PrePersist
    void prePersist() {
        if (updatedAt == null) {
            updatedAt = Instant.now();
        }
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    AppSetting toDomain() {
        return new AppSetting(key, value, updatedAt);
    }
}
