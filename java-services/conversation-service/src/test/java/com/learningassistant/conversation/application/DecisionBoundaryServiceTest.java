package com.learningassistant.conversation.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.conversation.domain.BoundaryRoute;
import org.junit.jupiter.api.Test;

class DecisionBoundaryServiceTest {
    private final DecisionBoundaryService service = new DecisionBoundaryService();

    @Test
    void simpleFactBypassesAi() {
        ChatRequest request = new ChatRequest("u1", "s1", "1+1等于几", "data-structure", false, false, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.SIMPLE_FACT);
        assertThat(decision.bypassAi()).isTrue();
        assertThat(service.directSimpleFactAnswer(request.question())).isEqualTo("2");
    }

    @Test
    void freshQuestionWithoutAllowWebIsDirectLimited() {
        ChatRequest request = new ChatRequest("u1", "s1", "今年 GPT 发布到哪个版本了", "data-structure", false, false, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.REALTIME_OR_FRESH);
        assertThat(decision.allowWeb()).isFalse();
        assertThat(decision.bypassAi()).isTrue();
    }

    @Test
    void freshQuestionWithAllowWebEntersQaGraphWithWebEnabled() {
        ChatRequest request = new ChatRequest("u1", "s1", "今年 GPT 发布到哪个版本了", "data-structure", false, true, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.REALTIME_OR_FRESH);
        assertThat(decision.allowWeb()).isTrue();
        assertThat(decision.requiresAi()).isTrue();
    }

    @Test
    void notebookOnlyBlocksWebEvenWhenClientAllowsIt() {
        ChatRequest request = new ChatRequest("u1", "s1", "今年 GPT 发布到哪个版本了", "data-structure", false, true, null);

        var decision = service.decide(request, SourcePolicy.NOTEBOOK_ONLY);

        assertThat(decision.allowWeb()).isFalse();
        assertThat(decision.bypassAi()).isTrue();
    }

    @Test
    void practiceGenerationRoutesToPracticeTask() {
        ChatRequest request = new ChatRequest("u1", "s1", "给我出题练习", "data-structure", false, false, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.PRACTICE_GENERATION);
        assertThat(decision.requiresAi()).isTrue();
        assertThat(decision.questionType()).isEqualTo("practice_generation");
    }

    @Test
    void practiceIntentWithSimpleArithmeticStillRoutesToPracticeTask() {
        ChatRequest request = new ChatRequest("u1", "s1", "给我出一道 1+1 的练习题", "data-structure", false, false, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.PRACTICE_GENERATION);
        assertThat(decision.requiresAi()).isTrue();
        assertThat(decision.questionType()).isEqualTo("practice_generation");
    }

    @Test
    void metaToolUsageBypassesNormalQaContext() {
        ChatRequest request = new ChatRequest("u1", "s1", "上一轮有没有联网搜索", "data-structure", false, true, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.META_TOOL_USAGE);
        assertThat(decision.bypassAi()).isTrue();
        assertThat(decision.questionType()).isEqualTo("meta_tool_usage");
    }

    @Test
    void metaToolUsageWithSimpleArithmeticStillBypassesNormalQaContext() {
        ChatRequest request = new ChatRequest("u1", "s1", "上一轮回答 1+1 时有没有联网搜索", "data-structure", false, true, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.META_TOOL_USAGE);
        assertThat(decision.bypassAi()).isTrue();
        assertThat(decision.questionType()).isEqualTo("meta_tool_usage");
    }

    @Test
    void normalTutoringEntersQaGraph() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);

        var decision = service.decide(request, SourcePolicy.OPEN_TOOLS);

        assertThat(decision.route()).isEqualTo(BoundaryRoute.QA_GRAPH);
        assertThat(decision.requiresAi()).isTrue();
    }
}
