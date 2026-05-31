package com.learningassistant.settings.infrastructure.config;

import com.learningassistant.settings.application.SettingsEnvironment;
import org.springframework.stereotype.Component;

@Component
public class SystemSettingsEnvironment implements SettingsEnvironment {
    @Override
    public String getenv(String name) {
        return System.getenv(name);
    }
}
