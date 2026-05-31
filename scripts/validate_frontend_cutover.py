from __future__ import annotations

import json
import re
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]

PUBLIC_OPERATION_DECL_RE = re.compile(
    r"^\s{2}([A-Za-z][A-Za-z0-9_]*): \{ method: ",
    re.MULTILINE,
)
PUBLIC_OPERATIONS_BLOCK_RE = re.compile(
    r"export const PUBLIC_API_OPERATIONS = \{\n(?P<body>.*?)\n\} as const;",
    re.DOTALL,
)
PUBLIC_OPERATION_REF_PATTERNS = (
    re.compile(
        r"\b(?:publicApiClient|publicApiNoRefreshClient)\s*\.\s*request\(\s*"
        r"[\"']([A-Za-z][A-Za-z0-9_]*)[\"']"
    ),
    re.compile(
        r"\b(?:buildPublicApiRequest|buildPublicServiceApiRequest|buildPublicApiPath|buildPublicServiceApiPath|publicApiPath|operationCall|apiUrl|operationPath)\(\s*"
        r"[\"']([A-Za-z][A-Za-z0-9_]*)[\"']"
    ),
    re.compile(r"\brawJsonOperation\([^,]+,\s*[\"']([A-Za-z][A-Za-z0-9_]*)[\"']"),
    re.compile(r"\bPUBLIC_API_OPERATIONS\.([A-Za-z][A-Za-z0-9_]*)\b"),
)

COMMON_FRONTEND_PUBLIC_OPERATIONS = frozenset(
    {
        "createPracticePack",
        "deleteSession",
        "getChatJob",
        "getModelSettings",
        "getUserProfile",
        "knowledgeMastery",
        "langsmithHealth",
        "latestQuiz",
        "learningCenter",
        "listSessions",
        "listNotebooks",
        "me",
        "modelHealth",
        "notebookKnowledgeStatus",
        "pollChatJob",
        "practiceRecommendations",
        "streamChat",
        "submitPracticeAttempt",
        "updateUserProfile",
        "uploadPdf",
        "uploadUrls",
        "userMemory",
    }
)

H5_FRONTEND_PUBLIC_OPERATIONS = COMMON_FRONTEND_PUBLIC_OPERATIONS | frozenset(
    {
        "changePassword",
        "completeRegister",
        "login",
        "logout",
        "refresh",
        "sendRegisterCode",
    }
)

TARO_FRONTEND_PUBLIC_OPERATIONS = COMMON_FRONTEND_PUBLIC_OPERATIONS | frozenset(
    {
        "chatSync",
        "wechatMiniLogin",
        "wechatMiniLogout",
        "wechatMiniRefresh",
    }
)

FRONTEND_COMPATIBILITY_ONLY_PUBLIC_OPERATIONS = frozenset(
    {
        "createNotebook",
        "createSubject",
        "deleteNotebook",
        "deleteSubject",
        "generateNotebookKnowledgeBase",
        "generateSubjectKnowledgeBase",
        "getNotebook",
        "getSubject",
        "legacyRegister",
        "listSubjects",
        "subjectKnowledgeStatus",
        "updateModelSettings",
        "updateNotebook",
        "updateSubject",
    }
)

H5_ADAPTER_SOURCES = (
    "frontend/lib/api.ts",
    "frontend/app/api/chat/route.ts",
)

TARO_ADAPTER_SOURCES = (
    "frontend-weapp/src/services/api.ts",
    "frontend-weapp/src/services/chat-stream.ts",
)


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def load_json(path: str) -> dict:
    return json.loads(read(path))


def format_set(values: set[str]) -> str:
    return ", ".join(sorted(values))


def public_operation_ids() -> set[str]:
    runtime = read("contracts/generated/typescript/runtime.ts")
    block = PUBLIC_OPERATIONS_BLOCK_RE.search(runtime)
    if not block:
        raise AssertionError("contracts/generated/typescript/runtime.ts has no PUBLIC_API_OPERATIONS block")
    operations = set(PUBLIC_OPERATION_DECL_RE.findall(block.group("body")))
    if not operations:
        raise AssertionError("contracts/generated/typescript/runtime.ts has no PUBLIC_API_OPERATIONS entries")
    return operations


def public_operation_refs(paths: tuple[str, ...]) -> set[str]:
    generated = public_operation_ids()
    refs: set[str] = set()
    for path in paths:
        source = read(path)
        for pattern in PUBLIC_OPERATION_REF_PATTERNS:
            refs.update(pattern.findall(source))
    return refs & generated


def assert_public_operation_refs(label: str, paths: tuple[str, ...], expected: frozenset[str]) -> None:
    refs = public_operation_refs(paths)
    missing = set(expected) - refs
    if missing:
        raise AssertionError(
            f"{label} adapter does not reference generated public operation(s): "
            f"{format_set(missing)} in {', '.join(paths)}"
        )


def assert_frontend_public_operation_inventory() -> None:
    generated = public_operation_ids()
    classified = (
        H5_FRONTEND_PUBLIC_OPERATIONS
        | TARO_FRONTEND_PUBLIC_OPERATIONS
        | FRONTEND_COMPATIBILITY_ONLY_PUBLIC_OPERATIONS
    )
    stale = set(classified) - generated
    missing = generated - set(classified)
    if stale:
        raise AssertionError(
            "frontend cutover public operation inventory references operation(s) "
            f"not generated from public OpenAPI: {format_set(stale)}"
        )
    if missing:
        raise AssertionError(
            "public OpenAPI operation(s) are not classified for frontend cutover: "
            f"{format_set(missing)}"
        )
    assert_public_operation_refs("H5", H5_ADAPTER_SOURCES, H5_FRONTEND_PUBLIC_OPERATIONS)
    assert_public_operation_refs("Taro", TARO_ADAPTER_SOURCES, TARO_FRONTEND_PUBLIC_OPERATIONS)


def assert_contains(path: str, text: str, needle: str) -> None:
    if needle not in text:
        raise AssertionError(f"{path} missing required frontend cutover marker: {needle}")


def assert_not_contains(path: str, text: str, needle: str) -> None:
    if needle in text:
        raise AssertionError(f"{path} must not contain frontend cutover marker: {needle}")


def assert_interface_contains(path: str, text: str, interface_name: str, needle: str) -> None:
    match = re.search(rf"export interface {re.escape(interface_name)} \{{(?P<body>.*?)\n\}}", text, re.DOTALL)
    if not match:
        raise AssertionError(f"{path} missing interface {interface_name}")
    if needle not in match.group("body"):
        raise AssertionError(
            f"{path} interface {interface_name} missing required frontend cutover marker: {needle}"
        )


def assert_script(package_path: str, script_name: str, *needles: str) -> None:
    payload = load_json(package_path)
    scripts = payload.get("scripts") or {}
    value = scripts.get(script_name)
    if not isinstance(value, str) or not value:
        raise AssertionError(f"{package_path} missing script {script_name}")
    for needle in needles:
        if needle not in value:
            raise AssertionError(f"{package_path} script {script_name} missing {needle!r}: {value}")


def assert_makefile_cutover_gate() -> None:
    makefile = read("Makefile")
    for needle in (
        "test-frontend-cutover-adapters:",
        "cd frontend && npm run test:next-config",
        "cd frontend && npm run test:chat-proxy",
        "cd frontend && npm run test:chat-sse",
        "cd frontend && npm run test:api-cutover",
        "cd frontend && npm run typecheck",
        "cd frontend-weapp && npm run test:config",
        "cd frontend-weapp && npm run test:chat-stream",
        "cd frontend-weapp && npm run test:chat-error-metadata",
        "cd frontend-weapp && npm run test:chat-stream-integration",
        "cd frontend-weapp && npm run test:api-cutover",
        "cd frontend-weapp && npm run typecheck",
        "check-refactor: test-backend test-graphs check-contracts check-required-refactor-coverage check-admin-console check-frontend-cutover test-frontend-cutover-adapters",
        "check-java-compose check-whitespace",
    ):
        assert_contains("Makefile", makefile, needle)


def assert_h5_cutover() -> None:
    api = read("frontend/lib/api.ts")
    next_config = read("frontend/next.config.mjs")
    chat_proxy = read("frontend/app/api/chat/route.ts")
    dashboard_page = read("frontend/app/dashboard/page.tsx")
    practice_page = read("frontend/app/practice/page.tsx")
    chat_page = read("frontend/app/chat/page.tsx")
    profile_page = read("frontend/app/profile/page.tsx")
    input_bar = read("frontend/components/InputBar.tsx")

    for needle in ("NEXT_PUBLIC_API_BASE", '?? "/api"', "credentials: \"include\""):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "MODEL_SWITCHING_STATUSES",
        "MODEL_SWITCHING_STATUSES.DEVELOPMENT",
        "ModelSwitchingStatusValue",
        "export type ModelSwitchingStatus = ModelSwitchingStatusValue",
        "model_switching_status?: ModelSwitchingStatus",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "QuizOptionKeyValue",
        "export type OptionKey = QuizOptionKeyValue",
        "key: OptionKey",
        "difficulty: string",
        "correct_option: OptionKey",
        "selected_option: OptionKey",
        "source_type: string",
        "KNOWLEDGE_MASTERY_LEVELS",
        "MasteryEvaluationResult as ContractMasteryEvaluationResult",
        "MasteryScoreBreakdown as ContractMasteryScoreBreakdown",
        "SessionMemory as ContractSessionMemory",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "PracticeAttemptAnalysisStatusValue",
        "export type MasteryScoreBreakdown = ContractMasteryScoreBreakdown",
        "export type MasteryEvaluationResult = ContractMasteryEvaluationResult",
        "export type PracticeAttemptSessionMemory = ContractSessionMemory",
        "session_memory?: PracticeAttemptSessionMemory | null",
        "analysis_status: PracticeAttemptAnalysisStatusValue",
        "normalizePracticeAttemptAnalysisStatus",
        "normalizeMasteryEvaluationResult",
        "MASTERY_EVALUATION_ANSWER_TYPES",
        "MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    assert_interface_contains(
        "frontend/lib/api.ts",
        api,
        "QuizItem",
        "difficulty: string;",
    )
    assert_interface_contains(
        "frontend/lib/api.ts",
        api,
        "QuizOption",
        "key: OptionKey;",
    )
    assert_interface_contains(
        "frontend/lib/api.ts",
        api,
        "QuizItem",
        "correct_option: OptionKey;",
    )
    for needle in (
        "PracticeGenerationStatusValue",
        "export interface PracticeGenerationStatusPayload",
        "status?: PracticeGenerationStatusValue",
        "generation_status?: PracticeGenerationStatusPayload",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "QuizRequestActionValue",
        "QuizRequestIntentValue",
        "QuizRequestSourceValue",
        "QuizQuestionTypeValue",
        "QuizDifficultyValue",
        "QuizTargetModuleValue",
        "export type QuizRequestAction = QuizRequestActionValue",
        "export type QuizRequestIntent = QuizRequestIntentValue",
        "export type QuizRequestSource = QuizRequestSourceValue",
        "export type QuizQuestionType = QuizQuestionTypeValue",
        "export type QuizDifficulty = QuizDifficultyValue",
        "export type QuizTargetModule = QuizTargetModuleValue",
        "action: QuizRequestAction",
        "question_type: QuizQuestionType",
        "target_module: QuizTargetModule",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "KnowledgeMasteryLevelValue",
        "LearningCenterFactSourceValue",
        "mastery_level: KnowledgeMasteryLevelValue",
        "subject_id?: string | null",
        "facts_source?: LearningCenterFactSourceValue",
        "LearningCenterStatusValue",
        "LearningCenterImportanceLevelValue",
        "LearningCenterExamFrequencyValue",
        "LearningCenterTestStatusValue",
        "LearningCenterNextMoveActionValue",
        "LearningCenterNextMoveRecommendedActionValue",
        "export type LearningCenterStatus = LearningCenterStatusValue",
        "export type LearningCenterImportance = LearningCenterImportanceLevelValue",
        "export type LearningCenterExamFrequency = LearningCenterExamFrequencyValue",
        "export type LearningCenterTestStatus = LearningCenterTestStatusValue",
        "export type LearningCenterNextMoveAction = LearningCenterNextMoveActionValue",
        "export type LearningCenterNextMoveRecommendedAction = LearningCenterNextMoveRecommendedActionValue",
        "importance: LearningCenterImportance",
        "exam_frequency: LearningCenterExamFrequency",
        "action: LearningCenterNextMoveAction",
        "test_status: LearningCenterTestStatus",
        "recommended_action?: LearningCenterNextMoveRecommendedAction | null",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    assert_interface_contains(
        "frontend/lib/api.ts",
        api,
        "KnowledgeMastery",
        "mastery_level: KnowledgeMasteryLevelValue;",
    )
    assert_interface_contains(
        "frontend/lib/api.ts",
        api,
        "LearningCenterResponse",
        "subject_id?: string | null;",
    )
    assert_interface_contains(
        "frontend/lib/api.ts",
        api,
        "LearningCenterResponse",
        "facts_source?: LearningCenterFactSourceValue;",
    )
    for needle in (
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS",
        "NotebookKnowledgeCoverageLevelValue",
        "coverage_level: NotebookKnowledgeCoverageLevelValue",
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.SPARSE",
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.EMPTY",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "allowWeb?: boolean",
        "sourcePolicy?: SourcePolicyValue",
        "clientRequestId?: string",
        "allow_web: Boolean(options.allowWeb)",
        "client_request_id: clientRequestId",
        '"X-Source-Policy"',
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "CHAT_JOB_RESPONSE_STATUSES",
        "CHAT_RESPONSE_STATUSES",
        "CHAT_JOB_MAX_POLL_MS",
        "pendingChatJob",
        "pollPendingChatJob",
        'buildPublicApiRequest("pollChatJob"',
        'buildPublicApiRequest("getChatJob"',
        "fallbackToGet",
        "chat_job_poll_timeout",
        "isExpectedPublicApiStatus",
        "readPublicApiStatusError",
        "chat_stream_status_contract_violation",
        "chat_job_http_status_contract_violation",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    h5_api_test = read("frontend/scripts/test-api-cutover.cjs")
    h5_chat_sse_test = read("frontend/scripts/test-chat-sse.cjs")
    for needle in ("optionalApiBoolean", "toApiBoolean"):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "success: toApiBoolean(payload.success)",
        "toApiBoolean(data.web_search_used)",
        "toApiBoolean(data.web_search_attempted)",
        "degraded: toApiBoolean(data.degraded)",
        "fallbackUsed: toApiBoolean(data.fallback_used)",
        "shouldSwitchTopic: toApiBoolean(quizRequest?.should_switch_topic)",
        "toApiBoolean(quizGenerationStatus.repair_model_used)",
    ):
        assert_contains("frontend/app/chat/page.tsx", chat_page, needle)
    for needle in ("chat_model_ok: \"false\"", "embedding_ready: \"false\""):
        assert_contains("frontend/scripts/test-api-cutover.cjs", h5_api_test, needle)
    assert_contains("frontend/scripts/test-chat-sse.cjs", h5_chat_sse_test, "retryable: \"false\"")
    for needle in (
        "buildPublicApiPath",
        "createPublicApiClient",
        "publicApiClient.request",
        "expectedStatuses?: readonly number[]",
        "successStatuses",
        "Unexpected response status",
        "publicApiPath",
        'buildPublicApiRequest("streamChat"',
        'buildPublicApiRequest("uploadPdf"',
        'publicApiClient.request("me")',
        'publicApiNoRefreshClient.request("login"',
        'publicApiNoRefreshClient.request("sendRegisterCode"',
        'publicApiNoRefreshClient.request("completeRegister"',
        'publicApiNoRefreshClient.request("refresh")',
        'publicApiNoRefreshClient.request("logout")',
        'publicApiNoRefreshClient.request("changePassword"',
        'publicApiClient.request("listNotebooks")',
        'request("createNotebook"',
        'request("updateNotebook"',
        'request("deleteNotebook"',
        'publicApiClient.request("notebookKnowledgeStatus"',
        'publicApiClient.request("uploadUrls"',
        'publicApiClient.request("knowledgeMastery"',
        'publicApiClient.request("learningCenter"',
        'publicApiClient.request("latestQuiz"',
        'publicApiClient.request("practiceRecommendations"',
        'publicApiClient.request("submitPracticeAttempt"',
        "client_request_id: payload.client_request_id",
        'publicApiClient.request("createPracticePack"',
        'publicApiClient.request("listSessions"',
        'publicApiClient.request("deleteSession"',
        'publicApiClient.request("getModelSettings")',
        'publicApiClient.request("modelHealth",',
        'publicApiClient.request("langsmithHealth")',
        "fetchLangSmithHealth",
        "query: { chat_model: chatModel }",
        "query: { subject_id: notebookId }",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    for needle in (
        "internalClientCalls[0].successStatuses",
    ):
        assert_contains("frontend/scripts/test-api-cutover.cjs", h5_api_test, needle)
    for needle in (
        "webSearchEnabled",
        "allowWeb: allowWebForRequest",
        "SOURCE_POLICIES.NOTEBOOK_ONLY",
        "sourcePolicy: sourcePolicyForRequest",
    ):
        assert_contains("frontend/app/chat/page.tsx", chat_page, needle)
    for needle in ("loadStoredNotebookId", "currentNotebookId", "fetchLearningCenter(userId, currentNotebookId)", "notebook: concept.subject_id"):
        assert_contains("frontend/app/dashboard/page.tsx", dashboard_page, needle)
    for needle in (
        'params.get("notebook")',
        "subject_id: learningCenterTarget.notebookId",
        "const nextNotebookId = result.subject_id || learningCenterTarget.notebookId",
        "persistStoredNotebookId(nextNotebookId)",
        "fetchLatestQuizBundle(userId, activeNotebookId)",
    ):
        assert_contains("frontend/app/practice/page.tsx", practice_page, needle)
    for needle in ("EditNotebookModal", "handleNotebookKnowledgeChanged", "追加 PDF / URL 到我的资料"):
        assert_contains("frontend/app/profile/page.tsx", profile_page, needle)
    for needle in ("Globe2", "onWebSearchChange", "webSearchEnabled"):
        assert_contains("frontend/components/InputBar.tsx", input_bar, needle)
    assert_script("frontend/package.json", "test:chat-sse", "scripts/test-chat-sse.cjs")
    assert_script("frontend/package.json", "test:chat-proxy", "scripts/test-chat-proxy-route.cjs")
    assert_script("frontend/package.json", "test:next-config", "scripts/test-next-config-cutover.cjs")
    assert_script("frontend/package.json", "test:api-cutover", "scripts/test-api-cutover.cjs")
    assert_script("frontend/package.json", "typecheck", "tsc --noEmit", "--incremental false")
    assert_script("frontend/package.json", "smoke:api-java", "scripts/smoke-api-java.cjs")
    chat_sse_test = read("frontend/scripts/test-chat-sse.cjs")
    for needle in (
        "buildPublicServiceApiRequest",
        'apiUrl("streamChat")',
        'apiUrl("pollChatJob"',
        'apiUrl("getChatJob"',
        "allow_web",
        "client_request_id",
        "X-Client-Request-ID",
        "chat_job_failed",
        "chat_job_status_contract_violation",
        "testPendingSseUnknownPollStatusFailsFast",
        "testPendingSseFallsBackToGetWhenPostPollUnavailable",
        "testInlineSseErrorEventSurfacesFailureMetadata",
        "testSseRejectsNonContractSuccessStatus",
        "testPendingSsePollRejectsNonContractSuccessStatus",
        "Unexpected response status 201",
        "error.jobId",
        'pollRequest.init.headers["X-Client-Request-ID"]',
        'fallbackGetPoll.init.headers["X-Request-ID"]',
        "chat SSE pending polling tests passed",
    ):
        assert_contains("frontend/scripts/test-chat-sse.cjs", chat_sse_test, needle)
    for needle in (
        "ChatConnectionError",
        "jobId?: string",
        "requestId?: string",
        "buildChatStreamFailure(parsedData",
        "chat_job_status_contract_violation",
        "chat_job_http_status_contract_violation",
    ):
        assert_contains("frontend/lib/api.ts", api, needle)
    api_cutover_test = read("frontend/scripts/test-api-cutover.cjs")
    for needle in (
        "buildPublicApiRequest",
        'operationCall("refresh")',
        "access token expired",
        'operationCall("userMemory"',
        'operationCall("knowledgeMastery"',
        'operationCall("latestQuiz", { user_id: "u1" }, { subject_id: "computer-network" })',
        'operationCall("knowledgeMastery", { user_id: "u1" }, { subject_id: "computer-network", limit: 25 })',
        'operationCall("practiceRecommendations", { user_id: "u1" }, { subject_id: "computer-network", limit: 6 })',
        'operationCall("getUserProfile"',
        'operationCall("learningCenter"',
        'operationCall("submitPracticeAttempt")',
        'operationCall("createPracticePack")',
        'operationCall("listSessions"',
        'operationCall("deleteSession"',
        'operationCall("getModelSettings")',
        "MODEL_SWITCHING_STATUSES.DEVELOPMENT",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES.QUEUED",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES.COMPLETED",
        "aiResultPublishPath",
        'aiTaskRoutingKey("qaResult")',
        "PUBLIC_API_OPERATIONS.latestQuiz.queryParameters",
        "PUBLIC_API_OPERATIONS.knowledgeMastery.queryParameters",
        "PUBLIC_API_OPERATIONS.practiceRecommendations.queryParameters",
        "PUBLIC_API_OPERATIONS.modelHealth.queryParameters",
        "PUBLIC_API_OPERATIONS.langsmithHealth.queryParameters",
        'buildPublicApiPath("latestQuiz"',
        'buildPublicApiPath("knowledgeMastery"',
        'buildPublicApiPath("practiceRecommendations"',
        'buildPublicApiPath("modelHealth"',
        'buildPublicApiPath("langsmithHealth")',
        'operationCall("modelHealth", {}, { chat_model: "gpt-5.4" })',
        'operationCall("langsmithHealth")',
        "LANGSMITH_HEALTH_STATUSES.DISABLED",
        "USER_STATUSES.ACTIVE",
        "MODEL_SWITCHING_STATUSES.DEVELOPMENT",
        "fetchLangSmithHealth",
        "has_api_key",
        "mastery[0].mastery_level",
        "learningCenter.subject_id",
        "learningCenter.facts_source",
        "fixtureMasteryEvaluation",
        'mastery_evaluation: { status: "queued" }',
        "assert.equal(attempt.mastery_evaluation, null)",
        "fallbackAttempt.mastery_evaluation.score_breakdown.accuracy",
        "Unknown path param subject_id for latestQuiz",
        "Missing path param user_id for latestQuiz",
        "Unknown query param notebook_id for latestQuiz",
        "INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.queryParameters",
        "const internalVectorOptions",
        'buildInternalApiRequest("searchAiWorkerPgvector", internalVectorOptions)',
        "internalVectorRequest.method, INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.method",
        'buildInternalApiPath("searchAiWorkerPgvector"',
        'buildInternalApiPath("startMasteryEvaluation")',
        'buildInternalApiRequest("getAiWorkerHealth")',
        "Unknown path param notebook_id for searchAiWorkerPgvector",
        "Unknown query param subject_id for searchAiWorkerPgvector",
        "credentials",
        "H5 API cutover tests passed",
    ):
        assert_contains("frontend/scripts/test-api-cutover.cjs", api_cutover_test, needle)
    h5_live_smoke = read("frontend/scripts/smoke-api-java.cjs")
    for needle in (
        "JAVA_STACK_API_BASE",
        "JAVA_STACK_SMOKE_FIXTURE_HOST",
        "PUBLIC_API_OPERATIONS",
        "publicOperationMatchers",
        "assertPublicGatewayRequest",
        "gateway request must match public OpenAPI operation",
        "buildPublicServiceApiRequest",
        "publicServiceBaseFromApiBase",
        "publicServiceUrl",
        "rawJsonOperation",
        '"legacyRegister"',
        '"refresh"',
        "H5 cookie refresh should preserve the authenticated user",
        "fetchUserMemory",
        "fetchKnowledgeMastery",
        "H5 memory read model should include weak_points",
        "H5 knowledge mastery read model should return an item list",
        "loginWithPassword",
        "ingestNotebookUrls",
        "uploadPDFToNotebook",
        "successful_urls",
        "total_pages",
        "sendChatSSE",
        "SOURCE_POLICIES.NOTEBOOK_ONLY",
        "SOURCE_POLICIES.OPEN_TOOLS",
        "assertChatSourcePolicyRequest",
        "X-Source-Policy",
        "H5 simple-fact live chat",
        "H5 practice-generation live chat",
        "runPracticeGenerationChatSse",
        "assertAiWorkerPracticeQuizEvent",
        "waitForAiWorkerLatestQuiz",
        "H5 chat-generated latest quiz",
        "chat-routed practice_generation",
        "QuestionGenerationGraph",
        "H5 realtime pending live chat",
        "runForcedFailedPendingChat",
        "publishForcedFailedAiResultUntilStopped",
        "clientRequestId",
        "smoke_forced_frontend_failure",
        "RABBITMQ_MANAGEMENT_BASE",
        "aiTaskExchange",
        "aiTaskRoutingKey",
        "rabbitExchangePublishPath",
        "updateAiRequestBinding",
        "pauseQaRequestRouting",
        "resumeQaRequestRouting",
        "JAVA_STACK_QA_REQUEST_QUEUE",
        "qa.result",
        "fetchLearningCenter",
        "fetchLatestQuizBundle(userId, notebookId)",
        "createPracticePack",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "practice attempt should return a contract analysis_status",
        "duplicate H5 practice attempt should reuse client_request_id idempotency",
        "retry-body-must-not-win",
        "waitForDashboardPracticeProjection",
        "H5 dashboard refresh after practice attempt",
        "dashboard refresh should project practice attempt",
        "hasLearningCenterConcept",
        "fetchModelHealth(modelConfig.current_model)",
        "fetchLangSmithHealth",
        "LangSmith health should expose redacted key readiness",
        "H5 session delete should return a generated message response",
        "assertUserScopedReadModelIsolation",
        "assertRejectsForbidden",
        "H5 mismatched userMemory",
        "H5 mismatched knowledgeMastery",
        "H5 mismatched learningCenter",
        "H5 mismatched latestQuiz",
        "assertPracticeUserScopedWriteIsolation",
        "H5 mismatched practiceRecommendations",
        "H5 mismatched createPracticePack",
        "H5 mismatched submitPracticeAttempt",
        "H5 live Java gateway cutover smoke passed",
    ):
        assert_contains("frontend/scripts/smoke-api-java.cjs", h5_live_smoke, needle)
    for forbidden in (
        "api.createNotebook(",
        "api.updateNotebook(",
        "api.deleteNotebook(",
        "api.generateNotebookKnowledgeBase(",
        "api.updateModelConfig(",
    ):
        assert_not_contains("frontend/scripts/smoke-api-java.cjs", h5_live_smoke, forbidden)
    for needle in ("observedJobId", "error.jobId || error.job_id", "error.retryable"):
        assert_contains("frontend/scripts/smoke-api-java.cjs", h5_live_smoke, needle)
    for operation in (
        'publicApiNoRefreshClient.request("login"',
        'publicApiNoRefreshClient.request("completeRegister"',
        'publicApiNoRefreshClient.request("sendRegisterCode"',
        'publicApiClient.request("me")',
        'publicApiClient.request("listNotebooks")',
        'request("createNotebook"',
        'request("updateNotebook"',
        'request("deleteNotebook"',
        'publicApiClient.request("uploadUrls"',
        'buildPublicApiRequest("streamChat"',
        'publicApiClient.request("createPracticePack"',
        'publicApiClient.request("submitPracticeAttempt"',
        'publicApiClient.request("getUserProfile"',
        'publicApiClient.request("listSessions"',
        'publicApiClient.request("knowledgeMastery"',
        'publicApiClient.request("learningCenter"',
        'publicApiClient.request("latestQuiz"',
        'publicApiClient.request("practiceRecommendations"',
        'publicApiClient.request("getModelSettings")',
        'publicApiClient.request("modelHealth",',
        "query: { chat_model: chatModel }",
        "query: { subject_id: notebookId }",
    ):
        assert_contains("frontend/lib/api.ts", api, operation)
    for needle in (
        "DEFAULT_INTERNAL_API_BASE",
        "absoluteApiBase",
        "process.env.INTERNAL_API_BASE",
        "process.env.NEXT_PUBLIC_API_BASE",
        'startsWith("http://")',
        'startsWith("https://")',
        "http://127.0.0.1:8000/api",
    ):
        assert_contains("frontend/next.config.mjs", next_config, needle)
    next_config_test = read("frontend/scripts/test-next-config-cutover.cjs")
    for needle in (
        "rewriteDestination",
        "testJavaInternalApiBaseDrivesApiRewrite",
        "testTrailingSlashIsNormalized",
        "testRelativePublicApiBaseCannotSelfProxy",
        "testAbsolutePublicApiBaseIsAllowedWhenInternalMissing",
        "H5 Next config cutover tests passed",
    ):
        assert_contains("frontend/scripts/test-next-config-cutover.cjs", next_config_test, needle)
    for needle in (
        "DEFAULT_INTERNAL_API_BASE",
        "absoluteApiBase",
        "process.env.INTERNAL_API_BASE",
        "process.env.NEXT_PUBLIC_API_BASE",
        'startsWith("http://")',
        'startsWith("https://")',
        "buildPublicApiRequest",
        'buildPublicApiRequest("streamChat")',
        "STREAM_CHAT_REQUEST.path",
        "STREAM_CHAT_REQUEST.method",
        "text/event-stream",
        "authorization",
        "x-client-request-id",
        "x-request-id",
        "x-source-policy",
    ):
        assert_contains("frontend/app/api/chat/route.ts", chat_proxy, needle)
    chat_proxy_test = read("frontend/scripts/test-chat-proxy-route.cjs")
    for needle in (
        "compileRoute",
        "buildPublicApiRequest",
        'buildPublicApiRequest("streamChat")',
        "testUsesGeneratedStreamChatRequestForUpstreamProxy",
        "testRelativePublicApiBaseCannotBecomeProxyUpstream",
        "testRetryableUpstreamStatusUsesSameGeneratedRequest",
        "client-proxy-1",
        "Bearer refresh-token",
        "notebook_only",
        "x-authenticated-user-id",
        "H5 chat proxy route tests passed",
    ):
        assert_contains("frontend/scripts/test-chat-proxy-route.cjs", chat_proxy_test, needle)
    assert_script(
        "frontend/package.json",
        "dev:java",
        "INTERNAL_API_BASE=http://127.0.0.1:8100/api",
        "NEXT_PUBLIC_API_BASE=/api",
    )


def assert_taro_cutover() -> None:
    api_transport = read("frontend-weapp/src/services/api-transport.ts")
    api = read("frontend-weapp/src/services/api.ts")
    api_types = read("frontend-weapp/src/types/api.ts")
    chat_stream = read("frontend-weapp/src/services/chat-stream.ts")
    chat_stream_core = read("frontend-weapp/src/services/chat-stream-core.ts")
    profile_page = read("frontend-weapp/src/pages/profile/index.tsx")
    dashboard_page = read("frontend-weapp/src/pages/dashboard/index.tsx")
    practice_page = read("frontend-weapp/src/pages/practice/index.tsx")
    learning_store = read("frontend-weapp/src/store/learning.ts")
    chat_stream_test = read("frontend-weapp/scripts/test-chat-stream-core.cjs")
    chat_stream_integration_test = read("frontend-weapp/scripts/test-chat-stream-integration.cjs")
    weapp_api_cutover_test = read("frontend-weapp/scripts/test-api-cutover.cjs")
    config = read("frontend-weapp/config/index.js")

    for needle in (
        "TARO_APP_API_BASE",
        "TARO_APP_API_TRANSPORT",
        "TARO_APP_CLOUD_ENV",
        "TARO_APP_CONTAINER_SERVICE",
        "callContainer",
        "X-Client-Request-ID",
        "existingClientRequestId",
    ):
        assert_contains("frontend-weapp/src/services/api-transport.ts", api_transport, needle)
    for needle in ("ModelSwitchingStatusValue", "export type ModelSwitchingStatus = ModelSwitchingStatusValue", "model_switching_status?: ModelSwitchingStatus"):
        assert_contains("frontend-weapp/src/types/api.ts", api_types, needle)
    for needle in ("MODEL_SWITCHING_STATUSES", "MODEL_SWITCHING_STATUSES.DEVELOPMENT"):
        assert_contains("frontend-weapp/src/services/api.ts", api, needle)
    for needle in (
        "QuizOptionKeyValue",
        "export type OptionKey = QuizOptionKeyValue",
        "key: OptionKey",
        "difficulty: string",
        "correct_option: OptionKey",
        "selected_option?: OptionKey",
        "source_type: string",
        "MasteryEvaluationResult as ContractMasteryEvaluationResult",
        "MasteryScoreBreakdown as ContractMasteryScoreBreakdown",
        "SessionMemory as ContractSessionMemory",
        "PracticeAttemptAnalysisStatusValue",
        "export type MasteryScoreBreakdown = ContractMasteryScoreBreakdown",
        "export type MasteryEvaluationResult = ContractMasteryEvaluationResult",
        "export type PracticeAttemptSessionMemory = ContractSessionMemory",
        "session_memory?: PracticeAttemptSessionMemory | null",
        "analysis_status: PracticeAttemptAnalysisStatusValue",
    ):
        assert_contains("frontend-weapp/src/types/api.ts", api_types, needle)
    assert_interface_contains(
        "frontend-weapp/src/types/api.ts",
        api_types,
        "QuizItem",
        "difficulty: string;",
    )
    assert_interface_contains(
        "frontend-weapp/src/types/api.ts",
        api_types,
        "QuizOption",
        "key: OptionKey;",
    )
    assert_interface_contains(
        "frontend-weapp/src/types/api.ts",
        api_types,
        "QuizItem",
        "correct_option: OptionKey;",
    )
    for needle in (
        "KNOWLEDGE_MASTERY_LEVELS",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "normalizePracticeAttemptAnalysisStatus",
        "normalizeMasteryEvaluationResult",
        "MASTERY_EVALUATION_ANSWER_TYPES",
        "MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS",
    ):
        assert_contains("frontend-weapp/src/services/api.ts", api, needle)
    for needle in (
        "PracticeGenerationStatusValue",
        "export interface PracticeGenerationStatusPayload",
        "status?: PracticeGenerationStatusValue",
        "generation_status?: PracticeGenerationStatusPayload",
    ):
        assert_contains("frontend-weapp/src/types/api.ts", api_types, needle)
    for needle in (
        "QuizRequestActionValue",
        "QuizRequestIntentValue",
        "QuizRequestSourceValue",
        "QuizQuestionTypeValue",
        "QuizDifficultyValue",
        "QuizTargetModuleValue",
        "export type QuizRequestAction = QuizRequestActionValue",
        "export type QuizRequestIntent = QuizRequestIntentValue",
        "export type QuizRequestSource = QuizRequestSourceValue",
        "export type QuizQuestionType = QuizQuestionTypeValue",
        "export type QuizDifficulty = QuizDifficultyValue",
        "export type QuizTargetModule = QuizTargetModuleValue",
        "action: QuizRequestAction",
        "question_type: QuizQuestionType",
        "target_module: QuizTargetModule",
    ):
        assert_contains("frontend-weapp/src/types/api.ts", api_types, needle)
    for needle in (
        "KnowledgeMasteryLevelValue",
        "LearningCenterFactSourceValue",
        "mastery_level: KnowledgeMasteryLevelValue",
        "subject_id?: string | null",
        "facts_source?: LearningCenterFactSourceValue",
        "LearningCenterStatusValue",
        "LearningCenterImportanceLevelValue",
        "LearningCenterExamFrequencyValue",
        "LearningCenterTestStatusValue",
        "LearningCenterNextMoveActionValue",
        "LearningCenterNextMoveRecommendedActionValue",
        "export type LearningCenterStatus = LearningCenterStatusValue",
        "export type LearningCenterImportance = LearningCenterImportanceLevelValue",
        "export type LearningCenterExamFrequency = LearningCenterExamFrequencyValue",
        "export type LearningCenterTestStatus = LearningCenterTestStatusValue",
        "export type LearningCenterNextMoveAction = LearningCenterNextMoveActionValue",
        "export type LearningCenterNextMoveRecommendedAction = LearningCenterNextMoveRecommendedActionValue",
        "importance: LearningCenterImportance",
        "exam_frequency: LearningCenterExamFrequency",
        "action: LearningCenterNextMoveAction",
        "test_status: LearningCenterTestStatus",
        "recommended_action?: LearningCenterNextMoveRecommendedAction | null",
    ):
        assert_contains("frontend-weapp/src/types/api.ts", api_types, needle)
    assert_interface_contains(
        "frontend-weapp/src/types/api.ts",
        api_types,
        "KnowledgeMastery",
        "mastery_level: KnowledgeMasteryLevelValue;",
    )
    assert_interface_contains(
        "frontend-weapp/src/types/api.ts",
        api_types,
        "LearningCenterResponse",
        "subject_id?: string | null;",
    )
    assert_interface_contains(
        "frontend-weapp/src/types/api.ts",
        api_types,
        "LearningCenterResponse",
        "facts_source?: LearningCenterFactSourceValue;",
    )
    for needle in (
        "NotebookKnowledgeCoverageLevelValue",
        "coverage_level: NotebookKnowledgeCoverageLevelValue",
    ):
        assert_contains("frontend-weapp/src/types/api.ts", api_types, needle)
    for operation in (
        "buildPublicApiPath",
        "createPublicApiClient",
        "publicApiClient.request",
        "expectedStatuses?: readonly number[]",
        "successStatuses",
        "Unexpected response status",
        "publicApiPath",
        'publicApiNoRefreshClient.request("wechatMiniLogin"',
        'publicApiNoRefreshClient.request("wechatMiniRefresh"',
        'publicApiNoRefreshClient.request("wechatMiniLogout"',
        'publicApiClient.request("me")',
        'publicApiClient.request("listNotebooks")',
        'publicApiClient.request("notebookKnowledgeStatus"',
        'buildPublicApiRequest("uploadPdf"',
        'publicApiClient.request("uploadUrls"',
        'publicApiClient.request("userMemory"',
        'publicApiClient.request("knowledgeMastery"',
        'publicApiClient.request("learningCenter"',
        'publicApiClient.request("latestQuiz"',
        'publicApiClient.request("practiceRecommendations"',
        'publicApiClient.request("createPracticePack"',
        'publicApiClient.request("submitPracticeAttempt"',
        "client_request_id: payload.clientRequestId",
        'publicApiClient.request("getUserProfile"',
        'publicApiClient.request("listSessions"',
        'publicApiClient.request("deleteSession"',
        'publicApiClient.request("getModelSettings")',
        'publicApiClient.request("updateModelSettings"',
        'publicApiClient.request("modelHealth",',
        'publicApiClient.request("langsmithHealth")',
        "fetchLangSmithHealth",
        "query: { chat_model: chatModel }",
        "query: { subject_id: notebookId }",
    ):
        assert_contains("frontend-weapp/src/services/api.ts", api, operation)
    profile = read("frontend-weapp/src/pages/profile/index.tsx")
    for forbidden in (
        "createNotebook",
        "updateNotebook",
        "deleteNotebook",
        "updateModelConfig",
        "updateModelSettings",
        "新增笔记本",
        "编辑笔记本",
        "删除笔记本",
    ):
        if forbidden in profile:
            raise AssertionError(
                f"frontend-weapp/src/pages/profile/index.tsx must not expose admin-gated public mutation: {forbidden}"
            )
    for needle in (
        "internalClientCalls[0].successStatuses",
    ):
        assert_contains("frontend-weapp/scripts/test-api-cutover.cjs", weapp_api_cutover_test, needle)
    for needle in (
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS",
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.SPARSE",
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.EMPTY",
    ):
        assert_contains("frontend-weapp/src/services/api.ts", api, needle)
    for needle in (
        "只读列表",
        "管理员后台维护",
        "fetchModelConfig",
        "fetchModelHealth",
        "大模型设置",
        "检查连接",
        "ingestNotebookUrls",
        "uploadNotebookFile",
        "chooseMessageFile",
        "上传 PDF",
        "URL 入库",
    ):
        assert_contains("frontend-weapp/src/pages/profile/index.tsx", profile_page, needle)
    for needle in ("const notebookId = getStoredNotebookId()", "fetchKnowledgeMastery(userId, notebookId)", "fetchLearningCenter(userId, notebookId)"):
        assert_contains("frontend-weapp/src/pages/dashboard/index.tsx", dashboard_page, needle)
    for needle in ("notebookId: concept.subject_id", "notebookId: concept.subject_id || subject.subject_id"):
        assert_contains("frontend-weapp/src/pages/dashboard/index.tsx", dashboard_page, needle)
    for needle in ("subject_id: target.notebookId", "result.subject_id || target.notebookId", "fetchLatestQuizBundle(userId, activeNotebookId)"):
        assert_contains("frontend-weapp/src/pages/practice/index.tsx", practice_page, needle)
    for needle in ("notebookId: normalizeNotebookId(value.notebookId || value.subjectId)", "notebookId: normalizeNotebookId(target.notebookId)"):
        assert_contains("frontend-weapp/src/store/learning.ts", learning_store, needle)
    assert_script("frontend-weapp/package.json", "test:config", "scripts/test-config-cutover.cjs")
    assert_script("frontend-weapp/package.json", "test:api-cutover", "scripts/test-api-cutover.cjs")
    assert_script("frontend-weapp/package.json", "test:chat-error-metadata", "scripts/test-chat-error-metadata.cjs")
    assert_script("frontend-weapp/package.json", "test:chat-stream-integration", "scripts/test-chat-stream-integration.cjs")
    assert_script("frontend-weapp/package.json", "typecheck", "tsc --noEmit")
    assert_script("frontend-weapp/package.json", "smoke:api-java", "scripts/smoke-api-java.cjs")
    weapp_api_cutover_test = read("frontend-weapp/scripts/test-api-cutover.cjs")
    for needle in (
        "buildPublicApiRequest",
        'operationCall("wechatMiniLogin")',
        'operationCall("wechatMiniRefresh")',
        "refreshAuthSession",
        '"access-2"',
        "Bearer access-2",
        '{ refresh_token: "refresh-2" }',
        'operationCall("userMemory"',
        'operationCall("knowledgeMastery"',
        'operationCall("latestQuiz", { user_id: "u1" }, { subject_id: "computer-network" })',
        'operationCall("knowledgeMastery", { user_id: "u1" }, { subject_id: "computer-network", limit: 25 })',
        'operationCall("practiceRecommendations", { user_id: "u1" }, { subject_id: "computer-network", limit: 6 })',
        'apiUrl("uploadPdf")',
        "uploadFile",
        'operationCall("uploadUrls")',
        'operationCall("learningCenter"',
        'operationCall("submitPracticeAttempt")',
        'operationCall("createPracticePack")',
        'operationCall("getModelSettings")',
        "MODEL_SWITCHING_STATUSES.DEVELOPMENT",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES.QUEUED",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES.COMPLETED",
        "aiResultPublishPath",
        'aiTaskRoutingKey("qaResult")',
        "PUBLIC_API_OPERATIONS.latestQuiz.queryParameters",
        "PUBLIC_API_OPERATIONS.knowledgeMastery.queryParameters",
        "PUBLIC_API_OPERATIONS.practiceRecommendations.queryParameters",
        "PUBLIC_API_OPERATIONS.modelHealth.queryParameters",
        "PUBLIC_API_OPERATIONS.langsmithHealth.queryParameters",
        'buildPublicApiPath("latestQuiz"',
        'buildPublicApiPath("knowledgeMastery"',
        'buildPublicApiPath("practiceRecommendations"',
        'buildPublicApiPath("modelHealth"',
        'buildPublicApiPath("langsmithHealth")',
        'operationCall("modelHealth", {}, { chat_model: "gpt-5.4" })',
        'operationCall("langsmithHealth")',
        "LANGSMITH_HEALTH_STATUSES.DISABLED",
        "USER_STATUSES.ACTIVE",
        "fetchLangSmithHealth",
        "has_api_key",
        "mastery.items[0].mastery_level",
        "learningCenter.subject_id",
        "learningCenter.facts_source",
        "fixtureMasteryEvaluation",
        'mastery_evaluation: { status: "queued" }',
        "assert.equal(attempt.mastery_evaluation, null)",
        "fallbackAttempt.mastery_evaluation.score_breakdown.accuracy",
        "Unknown path param subject_id for latestQuiz",
        "Missing path param user_id for latestQuiz",
        "Unknown query param notebook_id for latestQuiz",
        "INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.queryParameters",
        "const internalVectorOptions",
        'buildInternalApiRequest("searchAiWorkerPgvector", internalVectorOptions)',
        "internalVectorRequest.method, INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.method",
        'buildInternalApiPath("searchAiWorkerPgvector"',
        'buildInternalApiPath("startMasteryEvaluation")',
        'buildInternalApiRequest("getAiWorkerHealth")',
        "Unknown path param notebook_id for searchAiWorkerPgvector",
        "Unknown query param subject_id for searchAiWorkerPgvector",
        "Bearer access-1",
        "Taro API cutover tests passed",
    ):
        assert_contains("frontend-weapp/scripts/test-api-cutover.cjs", weapp_api_cutover_test, needle)
    weapp_live_smoke = read("frontend-weapp/scripts/smoke-api-java.cjs")
    for needle in (
        "JAVA_STACK_API_BASE",
        "JAVA_STACK_SMOKE_FIXTURE_HOST",
        "PUBLIC_API_OPERATIONS",
        "buildPublicServiceApiRequest",
        "publicServiceBaseFromApiBase",
        "publicServiceUrl",
        "publicOperationMatchers",
        "assertPublicGatewayRequest",
        "gateway request must match public OpenAPI operation",
        "loginWithWechatCode",
        "refreshAuthSession",
        "wechat mini refresh should succeed through the Java gateway",
        "wechat mini refresh should keep an access token",
        "wechat mini refresh should keep a refresh token",
        "assertStandardBearerRefreshAndLogout",
        "standard bearer refresh should preserve user id",
        "standard bearer refresh should rotate refresh token",
        "standard bearer logout should return a message",
        "expectedStatus: 401",
        "assertPersonalNotebookCrossUserIsolation",
        "Taro cross-user notebook fixture should return user id",
        "Taro personal notebook must not appear in another user's list",
        "Taro cross-user getNotebook",
        "Taro cross-user uploadUrls",
        "assertNotFoundEnvelope",
        "assertUserScopedReadModelIsolation",
        "assertRejectsForbidden",
        "Taro mismatched userMemory",
        "Taro mismatched knowledgeMastery",
        "Taro mismatched learningCenter",
        "Taro mismatched latestQuiz",
        "assertPracticeUserScopedWriteIsolation",
        "Taro mismatched practiceRecommendations",
        "Taro mismatched createPracticePack",
        "Taro mismatched submitPracticeAttempt",
        "fetchUserMemory",
        "fetchKnowledgeMastery",
        "Taro memory read model should include weak_points",
        "Taro knowledge mastery read model should include items",
        "ingestNotebookUrls",
        "uploadNotebookFile",
        "uploadFile",
        "successful_urls",
        "total_pages",
        "sendChatStream",
        "SOURCE_POLICIES.NOTEBOOK_ONLY",
        "SOURCE_POLICIES.OPEN_TOOLS",
        "assertChatSourcePolicyRequest",
        "X-Source-Policy",
        "Taro simple-fact live chat",
        "Taro practice-generation live chat",
        "assertAiWorkerPracticeQuizEvent",
        "waitForAiWorkerLatestQuiz",
        "Taro chat-generated latest quiz",
        "chat-routed practice_generation",
        "QuestionGenerationGraph",
        "Taro realtime pending live chat",
        "cloud_container_sync",
        "runForcedFailedPendingChat",
        "publishForcedFailedAiResultUntilStopped",
        "clientRequestId",
        "smoke_forced_weapp_failure",
        "RABBITMQ_MANAGEMENT_BASE",
        "aiTaskExchange",
        "aiTaskRoutingKey",
        "rabbitExchangePublishPath",
        "updateAiRequestBinding",
        "pauseQaRequestRouting",
        "resumeQaRequestRouting",
        "JAVA_STACK_QA_REQUEST_QUEUE",
        "qa.result",
        "fetchCurrentUser",
        "fetchLearningCenter",
        "fetchLatestQuizBundle(userId, notebookId)",
        "createPracticePack",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "practice attempt should return a contract analysis_status",
        "duplicate Taro practice attempt should reuse client_request_id idempotency",
        "retry-body-must-not-win",
        "waitForDashboardPracticeProjection",
        "Taro dashboard refresh after practice attempt",
        "dashboard refresh should project practice attempt",
        "hasLearningCenterConcept",
        "fetchModelHealth(modelConfig.current_model)",
        "fetchLangSmithHealth",
        "LangSmith health should expose redacted key readiness",
        "Taro session delete should return a generated message response",
        "Taro live Java gateway cutover smoke passed",
    ):
        assert_contains("frontend-weapp/scripts/smoke-api-java.cjs", weapp_live_smoke, needle)
    for forbidden in (
        "api.createNotebook(",
        "api.updateNotebook(",
        "api.deleteNotebook(",
        "api.generateNotebookKnowledgeBase(",
        "api.updateModelConfig(",
    ):
        assert_not_contains("frontend-weapp/scripts/smoke-api-java.cjs", weapp_live_smoke, forbidden)
    for operation in ('buildPublicApiRequest("chatSync"', 'buildPublicApiRequest("pollChatJob"', 'buildPublicApiRequest("getChatJob"', 'buildPublicApiRequest("streamChat"'):
        assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, operation)
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "buildPublicApiRequest")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "CHAT_RESPONSE_STATUSES")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "CHAT_JOB_RESPONSE_STATUSES")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "client_request_id")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "X-Client-Request-ID")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "source_policy?: SourcePolicyValue")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "X-Source-Policy")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "chatJobPollDecision")
    assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, "optionalApiBoolean")
    for needle in (
        "isExpectedContractStatus",
        "unexpectedContractStatusMessage",
        "chat_sync_status_contract_violation",
        "chat_stream_status_contract_violation",
        "chat_job_http_status_contract_violation",
    ):
        assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, needle)
    for needle in ("pendingStreamJob", "startPendingStreamJobPolling", "streamJobPollStarted"):
        assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, needle)
    for needle in ("ChatStreamError", "retryable?: boolean", "jobId?: string", "requestId?: string", "errorRetryableFromData"):
        assert_contains("frontend-weapp/src/services/chat-stream.ts", chat_stream, needle)
    chat_error_metadata_test = read("frontend-weapp/scripts/test-chat-error-metadata.cjs")
    chat_page = read("frontend-weapp/src/pages/chat/index.tsx")
    weapp_api_test = read("frontend-weapp/scripts/test-api-cutover.cjs")
    weapp_api = read("frontend-weapp/src/services/api.ts")
    for needle in ("optionalApiBoolean", "toApiBoolean"):
        assert_contains("frontend-weapp/src/services/api.ts", weapp_api, needle)
    for needle in (
        "success: item.success === undefined ? !item.error : toApiBoolean(item.success)",
        "toApiBoolean(data?.web_search_used)",
        "toApiBoolean(data?.web_search_attempted)",
        "degraded: toApiBoolean(data?.degraded)",
        "fallbackUsed: toApiBoolean(data?.fallback_used ?? data?.fallbackUsed)",
        "toApiBoolean(status?.repair_model_used ?? data?.repair_model_used)",
        "toApiBoolean(data?.is_synthetic_delta)",
    ):
        assert_contains("frontend-weapp/src/pages/chat/index.tsx", chat_page, needle)
    assert_contains("frontend-weapp/src/services/chat-stream-core.ts", chat_stream_core, "toApiBoolean(data?.is_synthetic_delta)")
    for needle in ("chat_model_ok: \"false\"", "embedding_ready: \"false\""):
        assert_contains("frontend-weapp/scripts/test-api-cutover.cjs", weapp_api_test, needle)
    for needle in (
        "compileApiTransportModule",
        "assertApiTransportKeepsClientRequestIdDistinctFromRequestId",
        '"X-Client-Request-ID": "client-original"',
        '"X-Request-ID": "req-poll"',
    ):
        assert_contains("frontend-weapp/scripts/test-api-cutover.cjs", weapp_api_test, needle)
    assert_contains("frontend-weapp/scripts/test-chat-error-metadata.cjs", chat_error_metadata_test, "retryable: \"false\"")
    for needle in ("normalizeChatErrorMetadata", "messageMeta", "diagnostics", "chat error metadata tests passed"):
        assert_contains("frontend-weapp/scripts/test-chat-error-metadata.cjs", chat_error_metadata_test, needle)
    for needle in ("normalizeChatErrorMetadata", "finalizeAssistantError", "errorReason", "renderErrorMeta"):
        assert_contains("frontend-weapp/src/pages/chat/index.tsx", chat_page, needle)
    for needle in (
        "SOURCE_POLICIES.NOTEBOOK_ONLY",
        "source_policy: sourcePolicyForRequest",
        "allow_web: allowWebForRequest",
    ):
        assert_contains("frontend-weapp/src/pages/chat/index.tsx", chat_page, needle)
    for needle in ("chatJobPollDecision", "boundedChatJobRetryAfterMs"):
        assert_contains("frontend-weapp/src/services/chat-stream-core.ts", chat_stream_core, needle)
        assert_contains("frontend-weapp/scripts/test-chat-stream-core.cjs", chat_stream_test, needle)
    for needle in ("CHAT_JOB_RESPONSE_STATUSES", "ChatJobResponseStatusValue"):
        assert_contains("frontend-weapp/src/services/chat-stream-core.ts", chat_stream_core, needle)
    for needle in ("chat_job_failed", "chat_job_status_contract_violation", "retryAfterMs: 10000", "status: \"completed\""):
        assert_contains("frontend-weapp/scripts/test-chat-stream-core.cjs", chat_stream_test, needle)
    for needle in (
        "sendChatStream",
        'operationPath("chatSync")',
        'operationPath("pollChatJob"',
        "chat_async_job",
        "chat_job_failed",
        "error.reason",
        "error.retryable",
        "error.jobId",
        "testSyncFallbackHttpFailurePreservesMetadata",
        "testSyncFallbackRejectsNonContractSuccessStatus",
        "testPendingJobPollRejectsNonContractSuccessStatus",
        "testChunkedCompletedStreamUsesDirectSseWithoutSyncFallback",
        "testChunkedPendingJobPollsUntilCompleted",
        "testChunkedSseErrorPreservesFailureMetadata",
        "testChunkedHttpFailurePreservesMetadata",
        "testChunkedRejectsNonContractSuccessStatus",
        "Unexpected response status 201",
        "testPendingJobPollFallsBackToGetWhenPostPollUnavailable",
        "job-sync-http-failed",
        "job-chunked-pending",
        "job-chunked-failed",
        "job-chunked-http-failed",
        "job-get-fallback",
        'operationPath("getChatJob"',
        "已切换 GET 轮询",
        "error.clientRequestId",
        "error.callId",
        "testSyncFallbackInlineFailureSurfacesError",
        "testPendingJobPollTransportErrorRetriesWithContractPath",
        "轮询暂时失败",
        "SOURCE_POLICIES.NOTEBOOK_ONLY",
        '"X-Source-Policy"',
        'calls[1].options.header["X-Client-Request-ID"]',
        "req-get-fallback-post",
        "chat-stream integration tests passed",
    ):
        assert_contains("frontend-weapp/scripts/test-chat-stream-integration.cjs", chat_stream_integration_test, needle)
    for needle in ("observedJobId", "error?.reason", "error.retryable"):
        assert_contains("frontend-weapp/scripts/smoke-api-java.cjs", weapp_live_smoke, needle)
    for needle in ("TARO_APP_API_BASE", "TARO_APP_API_TRANSPORT", "TARO_APP_CLOUD_ENV", "TARO_APP_CONTAINER_SERVICE"):
        assert_contains("frontend-weapp/config/index.js", config, needle)
    weapp_config_test = read("frontend-weapp/scripts/test-config-cutover.cjs")
    for needle in (
        "testDefaultRequestBuildKeepsFastApiRollbackBase",
        "testJavaGatewayBuildInjectsDirectGatewayBase",
        "testCloudContainerBuildInjectsContainerTransport",
        "testExplicitApiBaseWinsEvenForContainerBuild",
        "Taro config cutover tests passed",
    ):
        assert_contains("frontend-weapp/scripts/test-config-cutover.cjs", weapp_config_test, needle)
    assert_script(
        "frontend-weapp/package.json",
        "build:weapp:java",
        "TARO_APP_API_BASE=http://127.0.0.1:8100/api",
    )


def main() -> int:
    assert_makefile_cutover_gate()
    assert_frontend_public_operation_inventory()
    assert_h5_cutover()
    assert_taro_cutover()
    print("frontend cutover markers ok")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
