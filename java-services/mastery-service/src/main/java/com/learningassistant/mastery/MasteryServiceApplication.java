package com.learningassistant.mastery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class MasteryServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(MasteryServiceApplication.class, args);
    }
}
