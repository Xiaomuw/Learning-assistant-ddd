package com.learningassistant.mastery.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.KnowledgeMasteryResponse;
import com.learningassistant.contracts.generated.Contracts.LearningCenterResponse;
import com.learningassistant.contracts.generated.Contracts.Memory;
import com.learningassistant.mastery.application.MasteryApplicationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class MasteryController {
    private final MasteryApplicationService masteryApplicationService;

    public MasteryController(MasteryApplicationService masteryApplicationService) {
        this.masteryApplicationService = masteryApplicationService;
    }

    @GetMapping("/users/{user_id}/memory")
    public Memory memory(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("user_id") String userId
    ) {
        return MasteryContractMapper.memory(masteryApplicationService.memory(authenticatedUserId, userId));
    }

    @GetMapping("/users/{user_id}/knowledge/mastery")
    public KnowledgeMasteryResponse knowledgeMastery(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("user_id") String userId,
            @RequestParam(name = "subject_id", required = false) String subjectId,
            @RequestParam(name = "limit", defaultValue = "50") int limit
    ) {
        return MasteryContractMapper.knowledgeMastery(
                masteryApplicationService.knowledgeMastery(authenticatedUserId, userId, subjectId, limit)
        );
    }

    @GetMapping("/users/{user_id}/learning-center")
    public LearningCenterResponse learningCenter(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("user_id") String userId,
            @RequestParam(name = "subject_id", required = false) String subjectId
    ) {
        return MasteryContractMapper.learningCenter(
                masteryApplicationService.learningCenter(authenticatedUserId, userId, subjectId)
        );
    }
}
