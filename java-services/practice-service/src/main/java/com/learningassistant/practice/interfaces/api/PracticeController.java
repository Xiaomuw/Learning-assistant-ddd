package com.learningassistant.practice.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.LatestQuizResponse;
import com.learningassistant.contracts.generated.Contracts.PracticeAttemptRequest;
import com.learningassistant.contracts.generated.Contracts.PracticeAttemptResponse;
import com.learningassistant.contracts.generated.Contracts.PracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.PracticePackResponse;
import com.learningassistant.contracts.generated.Contracts.PracticeRecommendationsResponse;
import com.learningassistant.practice.application.PracticeApplicationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class PracticeController {
    private final PracticeApplicationService practiceApplicationService;

    public PracticeController(PracticeApplicationService practiceApplicationService) {
        this.practiceApplicationService = practiceApplicationService;
    }

    @GetMapping("/users/{user_id}/practice/recommendations")
    public PracticeRecommendationsResponse practiceRecommendations(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("user_id") String userId,
            @RequestParam(name = "subject_id", required = false) String subjectId,
            @RequestParam(name = "limit", defaultValue = "4") int limit
    ) {
        return PracticeContractMapper.recommendations(
                practiceApplicationService.recommendations(authenticatedUserId, userId, subjectId, limit)
        );
    }

    @GetMapping("/users/{user_id}/quiz/latest")
    public LatestQuizResponse latestQuiz(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("user_id") String userId,
            @RequestParam(name = "subject_id", required = false) String subjectId
    ) {
        return PracticeContractMapper.latestQuiz(
                practiceApplicationService.latestQuiz(authenticatedUserId, userId, subjectId)
        );
    }

    @PostMapping("/practice/packs")
    public PracticePackResponse createPracticePack(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody PracticePackRequest request
    ) {
        return PracticeContractMapper.practicePack(practiceApplicationService.createPack(
                authenticatedUserId,
                request.userId(),
                request.sessionId(),
                request.subjectId(),
                request.requestText(),
                PracticeContractMapper.quizItemPayload(request.currentPracticeQuestion()),
                PracticeContractMapper.quizItemsPayload(request.lastPracticePack()),
                request.context(),
                request.clientRequestId()
        ));
    }

    @PostMapping("/practice/attempts")
    public PracticeAttemptResponse submitPracticeAttempt(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody PracticeAttemptRequest request
    ) {
        return PracticeContractMapper.attempt(practiceApplicationService.submitAttempt(
                authenticatedUserId,
                request.userId(),
                request.sessionId(),
                request.subjectId(),
                PracticeContractMapper.quizItemPayload(request.quizItem()),
                request.selectedOption(),
                request.clientRequestId()
        ));
    }
}
