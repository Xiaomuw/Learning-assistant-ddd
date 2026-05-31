package com.learningassistant.mastery.infrastructure.conversation;

import com.learningassistant.mastery.application.MasteryApplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MasteryEvaluationTriggerScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(MasteryEvaluationTriggerScheduler.class);

    private final MasteryApplicationService masteryApplicationService;
    private final boolean enabled;
    private final int batchSize;
    private final int maxEventsPerBatch;

    public MasteryEvaluationTriggerScheduler(
            MasteryApplicationService masteryApplicationService,
            @Value("${mastery.evaluation-trigger.enabled:true}") boolean enabled,
            @Value("${mastery.evaluation-trigger.batch-size:50}") int batchSize,
            @Value("${mastery.evaluation-trigger.max-events-per-batch:50}") int maxEventsPerBatch
    ) {
        this.masteryApplicationService = masteryApplicationService;
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
        this.maxEventsPerBatch = Math.max(1, maxEventsPerBatch);
    }

    @Scheduled(
            initialDelayString = "${mastery.evaluation-trigger.initial-delay-ms:30000}",
            fixedDelayString = "${mastery.evaluation-trigger.fixed-delay-ms:60000}"
    )
    public void triggerPendingMasteryEvaluations() {
        if (!enabled) {
            return;
        }
        try {
            MasteryApplicationService.MasteryEvaluationTriggerResult result =
                    masteryApplicationService.triggerPendingMasteryEvaluations("", "", batchSize, maxEventsPerBatch);
            if (result.triggeredBatches() > 0) {
                LOGGER.info(
                        "triggered {} mastery evaluation batches from {} pending learning events",
                        result.triggeredBatches(),
                        result.scannedEvents()
                );
            }
        } catch (RuntimeException exc) {
            LOGGER.warn("scheduled mastery evaluation trigger failed", exc);
        }
    }
}
