package com.learningassistant.practice.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.GeneratedPracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackResponse;
import com.learningassistant.practice.application.PracticeApplicationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/practice")
public class InternalPracticeController {
    private final PracticeApplicationService practiceApplicationService;

    public InternalPracticeController(PracticeApplicationService practiceApplicationService) {
        this.practiceApplicationService = practiceApplicationService;
    }

    @PostMapping("/packs")
    public InternalPracticePackResponse createPracticePackInternal(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody InternalPracticePackRequest request
    ) {
        return PracticeContractMapper.internalPracticePack(practiceApplicationService.createPack(
                authenticatedUserId,
                request.userId(),
                request.sessionId(),
                request.subjectId(),
                request.requestText(),
                PracticeContractMapper.internalQuizItemPayload(request.currentPracticeQuestion()),
                PracticeContractMapper.internalQuizItemsPayload(request.lastPracticePack()),
                request.context(),
                request.clientRequestId()
        ));
    }

    @PostMapping("/generated-packs")
    public InternalPracticePackResponse persistGeneratedPracticePack(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody GeneratedPracticePackRequest request
    ) {
        return PracticeContractMapper.internalPracticePack(practiceApplicationService.persistGeneratedPack(
                authenticatedUserId,
                request.userId(),
                request.sessionId(),
                request.subjectId(),
                request.requestText(),
                request.clientRequestId(),
                PracticeContractMapper.internalQuizRequestPayload(request.quizRequest()),
                PracticeContractMapper.internalQuizItemsPayload(request.items()),
                PracticeContractMapper.generationStatusPayload(request.generationStatus()),
                request.errors(),
                request.message()
        ));
    }
}
