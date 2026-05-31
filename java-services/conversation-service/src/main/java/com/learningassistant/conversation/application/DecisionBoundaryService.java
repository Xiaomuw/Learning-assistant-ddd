package com.learningassistant.conversation.application;

import com.learningassistant.contracts.ai.AiTaskType;
import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.domain.BoundaryRoute;
import com.learningassistant.conversation.domain.RouteDecision;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class DecisionBoundaryService {
    private static final Pattern SIMPLE_ADDITION = Pattern.compile(".*?(\\d{1,6})\\s*[+＋]\\s*(\\d{1,6}).*");
    private static final Pattern SIMPLE_SUBTRACTION = Pattern.compile(".*?(\\d{1,6})\\s*[-－]\\s*(\\d{1,6}).*");

    public RouteDecision decide(ChatRequest request, SourcePolicy sourcePolicy) {
        String question = normalize(request.question());
        boolean notebookOnly = sourcePolicy == SourcePolicy.NOTEBOOK_ONLY;
        boolean allowWeb = request.webAllowedByClient() && !notebookOnly;

        if (isMetaToolUsage(question)) {
            return new RouteDecision(
                    BoundaryRoute.META_TOOL_USAGE,
                    null,
                    true,
                    false,
                    sourcePolicy,
                    Contracts.ChatResponseQuestionTypes.META_TOOL_USAGE,
                    "用户询问上一轮工具/联网调用记录。"
            );
        }

        if (isPracticeGeneration(question)) {
            return new RouteDecision(
                    BoundaryRoute.PRACTICE_GENERATION,
                    AiTaskType.PRACTICE_GENERATION,
                    false,
                    allowWeb,
                    sourcePolicy,
                    Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION,
                    "命中练习/出题请求。"
            );
        }

        if (isSimpleFact(question)) {
            return new RouteDecision(
                    BoundaryRoute.SIMPLE_FACT,
                    null,
                    true,
                    false,
                    sourcePolicy,
                    Contracts.ChatResponseQuestionTypes.SIMPLE_FACT,
                    "命中确定性简单事实/计算题，直接回答。"
            );
        }

        if (isRealtimeOrFresh(question)) {
            return new RouteDecision(
                    BoundaryRoute.REALTIME_OR_FRESH,
                    allowWeb ? AiTaskType.QA : null,
                    !allowWeb,
                    allowWeb,
                    sourcePolicy,
                    Contracts.ChatResponseQuestionTypes.REALTIME_OR_FRESH,
                    allowWeb ? "命中实时/新鲜度问题，且本轮允许联网。" : "命中实时/新鲜度问题，但本轮未允许联网。"
            );
        }

        return new RouteDecision(
                BoundaryRoute.QA_GRAPH,
                AiTaskType.QA,
                false,
                allowWeb,
                sourcePolicy,
                Contracts.ChatResponseQuestionTypes.CONCEPT,
                "解释、教学、notebook QA 或普通问答进入 QAGraph。"
        );
    }

    public String directSimpleFactAnswer(String question) {
        String normalized = normalize(question);
        Matcher addition = SIMPLE_ADDITION.matcher(normalized);
        if (addition.matches()) {
            long left = Long.parseLong(addition.group(1));
            long right = Long.parseLong(addition.group(2));
            return String.valueOf(left + right);
        }
        Matcher subtraction = SIMPLE_SUBTRACTION.matcher(normalized);
        if (subtraction.matches()) {
            long left = Long.parseLong(subtraction.group(1));
            long right = Long.parseLong(subtraction.group(2));
            return String.valueOf(left - right);
        }
        if (normalized.contains("http") && normalized.contains("应用层")) {
            return "HTTP 是应用层协议。";
        }
        return "这是一个可直接回答的简单事实，不需要检索资料。";
    }

    private boolean isSimpleFact(String question) {
        String lower = question.toLowerCase();
        return SIMPLE_ADDITION.matcher(question).matches()
                || SIMPLE_SUBTRACTION.matcher(question).matches()
                || lower.equals("http 是哪一层协议")
                || lower.equals("http是哪一层协议")
                || lower.contains("1+1等于几");
    }

    private boolean isPracticeGeneration(String question) {
        return question.contains("出题")
                || question.contains("练习")
                || question.contains("刷题")
                || question.contains("考我")
                || question.contains("再来几道");
    }

    private boolean isMetaToolUsage(String question) {
        return (question.contains("刚刚") || question.contains("上一轮"))
                && (question.contains("联网") || question.contains("搜索") || question.contains("工具"));
    }

    private boolean isRealtimeOrFresh(String question) {
        return question.contains("最新")
                || question.contains("今天")
                || question.contains("今年")
                || question.contains("现在")
                || question.contains("当前版本")
                || question.contains("发布到哪个版本");
    }

    private String normalize(String value) {
        return String.join(" ", String.valueOf(value == null ? "" : value).trim().split("\\s+"));
    }
}
