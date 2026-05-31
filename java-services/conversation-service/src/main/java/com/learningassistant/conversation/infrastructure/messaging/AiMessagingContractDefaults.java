package com.learningassistant.conversation.infrastructure.messaging;

import com.learningassistant.contracts.generated.Contracts;

final class AiMessagingContractDefaults {
    private AiMessagingContractDefaults() {
    }

    static String exchangeOrDefault(String configuredExchange) {
        if (configuredExchange != null && !configuredExchange.isBlank()) {
            return configuredExchange.trim();
        }
        return Contracts.aiTaskExchange(Contracts.AiTaskChannels.QA_REQUEST);
    }
}
