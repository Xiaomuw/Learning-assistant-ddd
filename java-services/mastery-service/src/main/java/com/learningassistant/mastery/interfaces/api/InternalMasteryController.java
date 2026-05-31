package com.learningassistant.mastery.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.contracts.generated.Contracts.LearningEvent;
import com.learningassistant.contracts.generated.Contracts.LearningEventsRequest;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationTriggerRequest;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationTriggerResponse;
import com.learningassistant.mastery.application.MasteryApplicationService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/mastery")
public class InternalMasteryController {
    private final MasteryApplicationService masteryApplicationService;
    private final int defaultTriggerBatchSize;
    private final int defaultMaxEventsPerBatch;

    public InternalMasteryController(
            MasteryApplicationService masteryApplicationService,
            @Value("${mastery.evaluation-trigger.batch-size:50}") int defaultTriggerBatchSize,
            @Value("${mastery.evaluation-trigger.max-events-per-batch:50}") int defaultMaxEventsPerBatch
    ) {
        this.masteryApplicationService = masteryApplicationService;
        this.defaultTriggerBatchSize = Math.max(1, defaultTriggerBatchSize);
        this.defaultMaxEventsPerBatch = Math.max(1, defaultMaxEventsPerBatch);
    }

    @PostMapping("/events")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AppendLearningEventsResponse appendEvents(
            @Valid @RequestBody LearningEventsRequest request
    ) {
        List<LearningEvent> events = request == null || request.events() == null ? List.of() : request.events();
        return MasteryContractMapper.appendLearningEvents(masteryApplicationService.appendEvents(
                events.stream().map(InternalMasteryController::toCommand).toList()
        ));
    }

    @PostMapping("/evaluation-triggers")
    public MasteryEvaluationTriggerResponse triggerPendingEvaluations(
            @RequestBody(required = false) MasteryEvaluationTriggerRequest request
    ) {
        int limit = request == null || request.limit() == null ? defaultTriggerBatchSize : request.limit();
        int maxEventsPerBatch = request == null || request.maxEventsPerBatch() == null
                ? defaultMaxEventsPerBatch
                : request.maxEventsPerBatch();
        return MasteryContractMapper.trigger(masteryApplicationService.triggerPendingMasteryEvaluations(
                request == null ? "" : request.userId(),
                request == null ? "" : request.subjectId(),
                limit,
                maxEventsPerBatch
        ));
    }

    private static MasteryApplicationService.LearningEventCommand toCommand(LearningEvent event) {
        return new MasteryApplicationService.LearningEventCommand(
                textValue(event.id()),
                textValue(event.eventType()),
                textValue(event.userId()),
                textValue(event.subjectId()),
                textValue(event.conceptId()),
                textValue(event.graphRunId()),
                textValue(event.hashKey()),
                event.payload() == null ? Map.of() : event.payload()
        );
    }

    private static String textValue(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
