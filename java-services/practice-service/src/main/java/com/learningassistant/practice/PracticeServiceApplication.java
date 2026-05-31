package com.learningassistant.practice;

import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
public class PracticeServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(PracticeServiceApplication.class, args);
    }
}

@RestController
class PracticeHealthController {
    @GetMapping("/health")
    Map<String, String> health() {
        return Map.of("status", "ok", "service", "practice-service");
    }
}
