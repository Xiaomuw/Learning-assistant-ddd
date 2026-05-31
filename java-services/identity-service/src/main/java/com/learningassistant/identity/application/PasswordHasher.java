package com.learningassistant.identity.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;
import java.util.Set;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.stereotype.Component;

@Component
public class PasswordHasher {
    private static final int ITERATIONS = 120_000;
    private static final int KEY_LENGTH = 256;
    private static final Set<String> COMMON_WEAK_PASSWORDS = Set.of(
            "12345678",
            "123456789",
            "1234567890",
            "11111111",
            "00000000",
            "password",
            "password1",
            "password12",
            "password123",
            "qwerty123",
            "admin123",
            "admin1234",
            "learningassistant"
    );

    private final SecureRandom secureRandom = new SecureRandom();

    public String hashPassword(String password) {
        validatePasswordPolicy(password);
        byte[] salt = new byte[16];
        secureRandom.nextBytes(salt);
        byte[] hash = pbkdf2(password, salt, ITERATIONS);
        return "pbkdf2_sha256$" + ITERATIONS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(hash);
    }

    public boolean verify(String password, String storedHash) {
        if (password == null || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        String[] parts = storedHash.split("\\$");
        if (parts.length != 4 || !"pbkdf2_sha256".equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(password, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException exc) {
            return false;
        }
    }

    public void validatePasswordPolicy(String password) {
        String raw = String.valueOf(password == null ? "" : password);
        String effective = raw.trim();
        if (effective.length() < 8) {
            throw IdentityApplicationException.validation("密码至少需要 8 位有效字符");
        }
        if (raw.length() > 128) {
            throw IdentityApplicationException.validation("密码不能超过 128 个字符");
        }
        String normalized = effective.toLowerCase().replaceAll("\\s+", "");
        if (COMMON_WEAK_PASSWORDS.contains(normalized)) {
            throw IdentityApplicationException.validation("密码过于常见，请换一个更安全的密码");
        }
        if (normalized.chars().distinct().count() <= 1) {
            throw IdentityApplicationException.validation("密码不能由同一个字符重复组成");
        }
    }

    private byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException exc) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 is unavailable", exc);
        }
    }
}
