package com.learningassistant.mastery.domain;

import java.util.Optional;

public interface UserMemoryRepository {
    Optional<UserMemory> findByUserId(String userId);

    UserMemory save(UserMemory memory);
}
