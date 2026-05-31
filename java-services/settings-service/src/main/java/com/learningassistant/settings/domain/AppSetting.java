package com.learningassistant.settings.domain;

import java.time.Instant;

public record AppSetting(String key, String value, Instant updatedAt) {
}
