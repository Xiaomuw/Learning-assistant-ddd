package com.learningassistant.conversation.domain;

import com.learningassistant.contracts.generated.Contracts;

public enum ChatJobStatus {
    PENDING(Contracts.ChatJobResponseStatuses.PENDING),
    COMPLETED(Contracts.ChatJobResponseStatuses.COMPLETED),
    FAILED(Contracts.ChatJobResponseStatuses.FAILED);

    private final String wireValue;

    ChatJobStatus(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static ChatJobStatus fromWireValue(String value) {
        for (ChatJobStatus status : values()) {
            if (status.wireValue.equals(value)) {
                return status;
            }
        }
        return PENDING;
    }
}
