package com.learningassistant.identity.application;

public record TokenClaims(String subject, String email, String type, String jti) {
}
