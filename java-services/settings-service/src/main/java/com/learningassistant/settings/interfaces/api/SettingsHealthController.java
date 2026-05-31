package com.learningassistant.settings.interfaces.api;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SettingsHealthController {
    @GetMapping("/health")
    Map<String, String> health() {
        return Map.of("status", "ok", "service", "settings-service");
    }
}
