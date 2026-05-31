package com.learningassistant.settings.domain;

import java.util.Optional;

public interface AppSettingRepository {
    Optional<AppSetting> findByKey(String key);

    AppSetting save(String key, String value);
}
