package com.learningassistant.contracts.ai;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.learningassistant.contracts.generated.Contracts;

public enum AiTaskType {
    QA(Contracts.AiTaskTypes.QA),
    PRACTICE_GENERATION(Contracts.AiTaskTypes.PRACTICE_GENERATION),
    MASTERY_EVALUATION(Contracts.AiTaskTypes.MASTERY_EVALUATION);

    private final String wireValue;

    AiTaskType(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    @JsonCreator
    public static AiTaskType fromWireValue(String value) {
        for (AiTaskType taskType : values()) {
            if (taskType.wireValue.equals(value)) {
                return taskType;
            }
        }
        throw new IllegalArgumentException("unsupported AI task type: " + value);
    }
}
