package com.learningassistant.contracts.ai;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.learningassistant.contracts.generated.Contracts;

public enum SourcePolicy {
    NOTEBOOK_ONLY(Contracts.SourcePolicies.NOTEBOOK_ONLY),
    NOTEBOOK_PLUS_EXTERNAL(Contracts.SourcePolicies.NOTEBOOK_PLUS_EXTERNAL),
    OPEN_TOOLS(Contracts.SourcePolicies.OPEN_TOOLS);

    private final String wireValue;

    SourcePolicy(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    @JsonCreator
    public static SourcePolicy fromWireValue(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank()) {
            return OPEN_TOOLS;
        }
        for (SourcePolicy policy : values()) {
            if (policy.wireValue.equals(normalized)) {
                return policy;
            }
        }
        throw new IllegalArgumentException("unsupported source_policy: " + normalized);
    }
}
