package com.learningassistant.mastery.interfaces.api;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MasteryHealthController {
    @GetMapping("/health")
    Map<String, String> health() {
        return Map.of("status", "ok", "service", "mastery-service");
    }
}
