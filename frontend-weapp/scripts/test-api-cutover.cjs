const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");
const {
  aiTaskExchange,
  aiTaskRoutingKey,
  buildInternalApiPath,
  buildInternalApiRequest,
  buildPublicApiPath,
  buildPublicApiRequest,
  buildPublicServiceApiRequest,
  createInternalApiClient,
  INTERNAL_API_OPERATIONS,
  LANGSMITH_HEALTH_STATUSES,
  MODEL_SWITCHING_STATUSES,
  PRACTICE_ATTEMPT_ANALYSIS_STATUSES,
  PUBLIC_API_OPERATIONS,
  USER_STATUSES,
} = require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));

function operationCall(operationId, params = {}, query = {}) {
  const request = buildPublicApiRequest(operationId, { pathParams: params, query });
  return `${request.method} ${request.path}`;
}

function apiUrl(operationId, params = {}, query = {}) {
  return `http://127.0.0.1:8100${buildPublicServiceApiRequest(operationId, { pathParams: params, query }).path}`;
}

function aiResultPublishPath(channelName) {
  return `/exchanges/%2F/${encodeURIComponent(aiTaskExchange(channelName))}/publish`;
}

function fixtureQuizItem() {
  return {
    difficulty: "basic",
    question: "What is DDD?",
    options: [
      { key: "A", text: "Domain-driven design" },
      { key: "B", text: "Data dump design" },
    ],
    correct_option: "A",
    explanation: "DDD models domain rules explicitly.",
    option_rationales: { A: "Correct", B: "Incorrect" },
    knowledge_point: "DDD",
    source_type: "ai_generated",
    source_name: "cutover-test",
    question_id: "q1",
  };
}

function fixtureMasteryItem() {
  return {
    user_id: "u1",
    subject_id: "computer-network",
    knowledge_point: "DDD",
    exposure_count: 2,
    attempt_count: 1,
    correct_count: 1,
    wrong_count: 0,
    mastery_score: 0.82,
    mastery_level: "learning",
    last_seen_at: "2026-05-17T00:00:00Z",
    last_practiced_at: "2026-05-17T00:00:00Z",
    updated_at: "2026-05-17T00:00:00Z",
  };
}

function fixtureMasteryEvaluation() {
  return {
    subject_id: "computer-network",
    knowledge_point: "DDD",
    answer_type: "mcq",
    normalized_answer: "A",
    is_correct: true,
    score: 1,
    mastery_score: 0.82,
    mastery_level: "mastered",
    weak_points: [],
    feedback: "掌握稳定。",
    score_breakdown: {
      accuracy: 1,
      completeness: 1,
      understanding_depth: 0.8,
      confidence: 0.9,
      rag_doc_count: 2,
      low_confidence: false,
      issues: [],
    },
    retrieval_diagnosis: "ok",
    reference_doc_count: 2,
  };
}

function compileApiModule(transportOverrides = {}) {
  const calls = [];
  const uploads = [];
  const effects = [];
  const authState = {
    user: null,
    accessToken: null,
    refreshToken: "refresh-before-login",
  };

  const source = fs.readFileSync(path.join(root, "src/services/api.ts"), "utf8");
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2020,
      esModuleInterop: true,
    },
  });

  async function callApiTransport(pathname, options = {}) {
    const method = options.method || "GET";
    calls.push({ path: pathname, method, options });
    const callKey = `${method} ${pathname}`;
    if (Object.prototype.hasOwnProperty.call(transportOverrides, callKey)) {
      const override = transportOverrides[callKey];
      return typeof override === "function" ? override(pathname, options) : override;
    }
    switch (callKey) {
      case operationCall("wechatMiniLogin"):
        return {
          statusCode: 200,
          data: {
            user: { id: "u1", email: "u1@example.test", display_name: "User One", status: USER_STATUSES.ACTIVE },
            access_token: "access-1",
            refresh_token: "refresh-1",
          },
        };
      case operationCall("wechatMiniRefresh"):
        return {
          statusCode: 200,
          data: {
            user: { id: "u1", email: "u1@example.test", display_name: "User One", status: USER_STATUSES.ACTIVE },
            access_token: "access-2",
            refresh_token: "refresh-2",
          },
        };
      case operationCall("wechatMiniLogout"):
        return { statusCode: 200, data: { message: "ok" } };
      case operationCall("listNotebooks"):
        return { statusCode: 200, data: [] };
      case operationCall("notebookKnowledgeStatus", { subject_id: "computer-network" }):
        return {
          statusCode: 200,
          data: {
            subject_id: "computer-network",
            collection_name: "computer-network",
            doc_count: 1,
            chapter_count: 1,
            url_count: 0,
            pdf_count: 0,
            personal_ready: "0",
            embedding_ready: "false",
          },
        };
      case operationCall("uploadUrls"):
        return {
          statusCode: 200,
          data: {
            subject_id: "computer-network",
            total_urls: 1,
            successful_urls: 1,
            total_chunks: 2,
            message: "queued",
          },
        };
      case operationCall("getUserProfile", { user_id: "u1" }):
      case operationCall("updateUserProfile", { user_id: "u1" }):
        return {
          statusCode: 200,
          data: {
            user_id: "u1",
            display_name: "User One",
            agent_style_name: "coach",
            agent_style_prompt: "Be concise.",
            onboarding_completed: true,
          },
        };
      case operationCall("userMemory", { user_id: "u1" }):
        return {
          statusCode: 200,
          data: {
            weak_points: ["DDD"],
            error_count: { DDD: 1 },
            recent_topics: ["DDD"],
            last_session: "s1",
          },
        };
      case operationCall("knowledgeMastery", { user_id: "u1" }, { subject_id: "computer-network", limit: 25 }):
        return {
          statusCode: 200,
          data: {
            user_id: "u1",
            subject_id: "computer-network",
            items: [fixtureMasteryItem()],
          },
        };
      case operationCall("learningCenter", { user_id: "u1" }, { subject_id: "computer-network" }):
        return {
          statusCode: 200,
          data: {
            user_id: "u1",
            subject_id: "computer-network",
            subjects: [],
            next_move: null,
            facts_source: "graph",
          },
        };
      case operationCall("latestQuiz", { user_id: "u1" }, { subject_id: "computer-network" }):
        return {
          statusCode: 200,
          data: {
            session_id: "s1",
            subject_id: "computer-network",
            quiz_items: [fixtureQuizItem()],
          },
        };
      case operationCall("practiceRecommendations", { user_id: "u1" }, { subject_id: "computer-network", limit: 6 }):
        return { statusCode: 200, data: { subject_id: "computer-network", items: [] } };
      case operationCall("submitPracticeAttempt"):
        return {
          statusCode: 200,
          data: {
            is_correct: true,
            selected_option: "A",
            correct_option: "A",
            explanation: "Correct.",
            option_rationales: { A: "Correct" },
            memory: { weak_points: [], error_count: {}, recent_topics: [] },
            mastery_evaluation: { status: "queued" },
            analysis_status: PRACTICE_ATTEMPT_ANALYSIS_STATUSES.QUEUED,
          },
        };
      case operationCall("createPracticePack"):
        return {
          statusCode: 200,
          data: {
            subject_id: "computer-network",
            quiz_request: {
              is_quiz_request: true,
              action: "generate_practice_pack",
              intent: "quiz_generation",
              topic: "DDD",
              source: "explicit_user_input",
              question_type: "single_choice",
              difficulty: "easy",
              count: 1,
              target_module: "practice",
              need_clarification: false,
              recommended_options: [],
              reason: "test",
            },
            items: [fixtureQuizItem()],
          },
        };
      case operationCall("listSessions", { user_id: "u1" }):
        return {
          statusCode: 200,
          data: [
            {
              id: "s1",
              subject_id: "computer-network",
              title: "DDD",
              messages: [],
              updated_at: "2026-05-17T00:00:00Z",
            },
          ],
        };
      case operationCall("deleteSession", { user_id: "u1", session_id: "s1" }):
        return { statusCode: 200, data: { message: "deleted" } };
      case operationCall("getModelSettings"):
        return {
          statusCode: 200,
          data: {
            current_model: "gpt-5.4",
            embedding_model: "text-embedding-3-large",
            available_models: [
              { id: "gpt-5.4", label: "GPT-5.4", provider: "OpenAI", family: "GPT" },
            ],
            model_switching_enabled: "true",
          },
        };
      case operationCall("modelHealth", {}, { chat_model: "gpt-5.4" }):
        return {
          statusCode: 200,
          data: {
            chat_model: "gpt-5.4",
            chat_model_ok: "false",
            model_switching_enabled: "true",
            supports_tool_calling: "1",
            supports_structured_output: "0",
          },
        };
      case operationCall("langsmithHealth"):
        return {
          statusCode: 200,
          data: {
            status: LANGSMITH_HEALTH_STATUSES.DISABLED,
            enabled: false,
            project: "learning-assistant",
            endpoint: "https://api.smith.langchain.com",
            has_api_key: false,
            sdk_available: false,
            client_ready: false,
            langchain_tracing_v2: false,
            langchain_project: "learning-assistant",
            langchain_endpoint: "https://api.smith.langchain.com",
          },
        };
      default:
        throw new Error(`unexpected transport call ${method} ${pathname}`);
    }
  }

  const module = { exports: {} };
  const sandbox = {
    URLSearchParams,
    console,
    module,
    exports: module.exports,
    require(specifier) {
      if (specifier === "@tarojs/taro") {
        return {
          __esModule: true,
          default: {
            reLaunch: (payload) => effects.push(["reLaunch", payload]),
            uploadFile: async (options) => {
              uploads.push(options);
              return {
                statusCode: 200,
                data: JSON.stringify({
                  subject_id: "computer-network",
                  filename: "lesson.pdf",
                  total_pages: 1,
                  indexed_count: 3,
                  total_chunks: 3,
                  message: "uploaded",
                }),
              };
            },
          },
        };
      }
      if (specifier === "@/store/auth") {
        return {
          clearAuthSession: () => {
            authState.user = null;
            authState.accessToken = null;
            authState.refreshToken = null;
            effects.push(["clearAuthSession"]);
          },
          getAccessToken: () => authState.accessToken,
          getAuthUser: () => authState.user,
          getRefreshToken: () => authState.refreshToken,
          isAccessTokenExpired: () => false,
          persistAuthSession: (payload) => {
            authState.user = payload.user;
            authState.accessToken = payload.access_token;
            authState.refreshToken = payload.refresh_token;
            effects.push(["persistAuthSession", payload.user.id]);
          },
          updateAuthTokens: (payload) => {
            authState.accessToken = payload.access_token;
            authState.refreshToken = payload.refresh_token;
            effects.push(["updateAuthTokens", payload.user.id]);
          },
        };
      }
      if (specifier === "@/services/api-transport") {
        return {
          API_BASE: "http://127.0.0.1:8100/api",
          callApiTransport,
        };
      }
      if (specifier === "@/types/api") {
        return { DEFAULT_NOTEBOOK_ID: "data-structure" };
      }
      if (specifier === "../../../contracts/generated/typescript/runtime") {
        return require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));
      }
      return require(specifier);
    },
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), "weapp-api-cutover-test.cjs"),
  });

  return { api: module.exports, calls, uploads, effects, authState };
}

function compileApiTransportModule(taroRequest) {
  const source = fs.readFileSync(path.join(root, "src/services/api-transport.ts"), "utf8");
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2020,
      esModuleInterop: true,
    },
  });
  const module = { exports: {} };
  const sandbox = {
    console,
    module,
    exports: module.exports,
    process: {
      env: {
        TARO_APP_API_BASE: "http://127.0.0.1:8100/api",
        TARO_APP_API_TRANSPORT: "request",
      },
    },
    require(specifier) {
      if (specifier === "@tarojs/taro") {
        return {
          __esModule: true,
          default: {
            request: taroRequest,
          },
        };
      }
      return require(specifier);
    },
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), "weapp-api-transport-test.cjs"),
  });
  return module.exports;
}

function plain(value) {
  return JSON.parse(JSON.stringify(value));
}

async function assertPublicErrorMessage(payload, expectedMessage) {
  const { api } = compileApiModule({
    [operationCall("modelHealth")]: { statusCode: 503, data: payload },
  });

  await assert.rejects(
    () => api.fetchModelHealth(),
    (error) => {
      assert.equal(error.message, expectedMessage);
      return true;
    },
  );
}

async function assertApiTransportKeepsClientRequestIdDistinctFromRequestId() {
  const requests = [];
  const transport = compileApiTransportModule(async (options) => {
    requests.push(options);
    return {
      statusCode: 200,
      data: { ok: true },
      header: { "X-Request-ID": "req-response" },
    };
  });

  const response = await transport.callApiTransport("/chat/jobs/job-1/poll", {
    method: "POST",
    header: {
      "X-Client-Request-ID": "client-original",
      "X-Request-ID": "req-poll",
    },
  });

  assert.equal(requests[0].header["X-Client-Request-ID"], "client-original");
  assert.equal(requests[0].header["X-Request-ID"], "req-poll");
  assert.equal(response.clientRequestId, "client-original");
  assert.equal(response.requestId, "req-response");
}

(async () => {
  assert.equal(aiTaskRoutingKey("qaResult"), "qa.result");
  assert.equal(aiResultPublishPath("qaResult"), "/exchanges/%2F/learning.ai/publish");
  {
    const { api } = compileApiModule();
    assert.equal(api.toApiBoolean("false"), false);
    assert.equal(api.toApiBoolean("1"), true);
    assert.equal(api.toApiBoolean("unexpected", true), true);
    assert.equal(api.optionalApiBoolean("0"), false);
  }
  assert.deepEqual(PUBLIC_API_OPERATIONS.latestQuiz.pathParameters, ["user_id"]);
  assert.deepEqual(PUBLIC_API_OPERATIONS.latestQuiz.queryParameters, ["subject_id"]);
  assert.deepEqual(PUBLIC_API_OPERATIONS.knowledgeMastery.queryParameters, ["limit", "subject_id"]);
  assert.deepEqual(PUBLIC_API_OPERATIONS.practiceRecommendations.queryParameters, ["limit", "subject_id"]);
  assert.deepEqual(PUBLIC_API_OPERATIONS.modelHealth.queryParameters, ["chat_model"]);
  assert.deepEqual(PUBLIC_API_OPERATIONS.langsmithHealth.queryParameters, []);
  assert.equal(
    buildPublicApiPath("latestQuiz", { user_id: "u1" }, { subject_id: "computer-network" }),
    "/users/u1/quiz/latest?subject_id=computer-network",
  );
  assert.equal(
    buildPublicApiPath("knowledgeMastery", { user_id: "u1" }, { subject_id: "computer-network", limit: 25 }),
    "/users/u1/knowledge/mastery?subject_id=computer-network&limit=25",
  );
  assert.equal(
    buildPublicApiPath("practiceRecommendations", { user_id: "u1" }, { subject_id: "computer-network", limit: 6 }),
    "/users/u1/practice/recommendations?subject_id=computer-network&limit=6",
  );
  assert.equal(
    buildPublicApiPath("modelHealth", {}, { chat_model: "gpt-5.4" }),
    "/settings/model/health?chat_model=gpt-5.4",
  );
  assert.equal(
    buildPublicApiPath("langsmithHealth"),
    "/settings/observability/langsmith/health",
  );
  assert.throws(
    () => buildPublicApiPath("latestQuiz", { user_id: "u1" }, { notebook_id: "computer-network" }),
    /Unknown query param notebook_id for latestQuiz/,
  );
  assert.throws(
    () => buildPublicApiPath("latestQuiz", { user_id: "u1" }, { notebook_id: "" }),
    /Unknown query param notebook_id for latestQuiz/,
  );
  assert.throws(
    () => buildPublicApiPath("latestQuiz", {
      user_id: "u1",
      subject_id: "computer-network",
    }, { subject_id: "computer-network" }),
    /Unknown path param subject_id for latestQuiz/,
  );
  assert.throws(
    () => buildPublicApiPath("latestQuiz", {
      user_id: "u1",
      subject_id: "",
    }, { subject_id: "computer-network" }),
    /Unknown path param subject_id for latestQuiz/,
  );
  assert.throws(
    () => buildPublicApiPath("latestQuiz", { user_id: "" }, { subject_id: "computer-network" }),
    /Missing path param user_id for latestQuiz/,
  );
  assert.throws(
    () => buildPublicApiPath("latestQuiz", { user_id: "   " }, { subject_id: "computer-network" }),
    /Missing path param user_id for latestQuiz/,
  );
  assert.deepEqual(INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.queryParameters, [
    "notebook_id",
    "query",
    "top_k",
    "user_id",
  ]);
  const internalVectorOptions = {
    query: {
      user_id: "u1",
      notebook_id: "computer-network",
      query: "DDD",
      top_k: 3,
    },
  };
  const internalVectorRequest = buildInternalApiRequest("searchAiWorkerPgvector", internalVectorOptions);
  assert.equal(
    buildInternalApiPath("searchAiWorkerPgvector", {}, internalVectorOptions.query),
    internalVectorRequest.path,
  );
  assert.throws(
    () => buildInternalApiPath("searchAiWorkerPgvector", {}, { subject_id: "computer-network" }),
    /Unknown query param subject_id for searchAiWorkerPgvector/,
  );
  assert.throws(
    () => buildInternalApiPath("searchAiWorkerPgvector", { notebook_id: "computer-network" }),
    /Unknown path param notebook_id for searchAiWorkerPgvector/,
  );
  const smokeSource = fs.readFileSync(path.join(root, "scripts/smoke-api-java.cjs"), "utf8");
  assert.ok(
    smokeSource.includes('specifier === "../../../contracts/generated/typescript/runtime"'),
    "Taro live smoke must map the generated contract runtime for VM-compiled service modules",
  );
  assert.equal(internalVectorRequest.operationId, "searchAiWorkerPgvector");
  assert.equal(internalVectorRequest.method, INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.method);
  assert.equal(internalVectorRequest.body, undefined);
  const internalMasteryRequest = buildInternalApiRequest("startMasteryEvaluation", {
    body: {
      user_id: "u1",
      notebook_id: "computer-network",
      client_request_id: "weapp-internal-contract-test",
      payload: { learning_events: [] },
    },
  });
  assert.equal(internalMasteryRequest.method, INTERNAL_API_OPERATIONS.startMasteryEvaluation.method);
  assert.equal(internalMasteryRequest.path, buildInternalApiPath("startMasteryEvaluation"));
  assert.equal(internalMasteryRequest.body.client_request_id, "weapp-internal-contract-test");
  const internalClientCalls = [];
  const internalClient = createInternalApiClient(async (request) => {
    internalClientCalls.push(request);
    return { status: "ok", embedding_model_ready: true };
  });
  const internalHealth = await internalClient.request("getAiWorkerHealth");
  assert.equal(internalHealth.status, "ok");
  assert.deepEqual(internalClientCalls[0], buildInternalApiRequest("getAiWorkerHealth"));
  assert.deepEqual(internalClientCalls[0].successStatuses, INTERNAL_API_OPERATIONS.getAiWorkerHealth.successStatuses);
  await assertPublicErrorMessage({
    detail: "",
    error: "Bad Gateway",
    reason: "gateway_upstream_unavailable",
    code: "gateway_proxy_failed",
  }, "Bad Gateway");
  await assertPublicErrorMessage({
    detail: "",
    reason: "gateway_upstream_unavailable",
    code: "gateway_proxy_failed",
  }, "gateway_upstream_unavailable");
  await assertPublicErrorMessage({
    detail: "",
    code: "gateway_proxy_failed",
  }, "gateway_proxy_failed");
  await assertApiTransportKeepsClientRequestIdDistinctFromRequestId();

  const { api, calls, uploads, effects, authState } = compileApiModule();
  const quizItem = fixtureQuizItem();
  const lockedModelConfig = api.normalizeModelConfig({
    current_model: "gpt-5.4",
    embedding_model: "text-embedding-3-large",
    available_models: [
      { id: "gpt-5.4", label: "GPT-5.4", provider: "OpenAI", family: "GPT" },
    ],
    model_switching_enabled: false,
  });
  assert.equal(lockedModelConfig.model_switching_status, MODEL_SWITCHING_STATUSES.DEVELOPMENT);
  const stringEnabledModelConfig = api.normalizeModelConfig({
    current_model: "gpt-5.4",
    embedding_model: "text-embedding-3-large",
    available_models: [
      { id: "gpt-5.4", label: "GPT-5.4", provider: "OpenAI", family: "GPT" },
    ],
    model_switching_enabled: "true",
  });
  assert.equal(stringEnabledModelConfig.model_switching_enabled, true);

  await api.loginWithWechatCode("wx-code", "User One");
  assert.equal(await api.refreshAuthSession(), true);
  assert.equal(authState.accessToken, "access-2");
  assert.equal(authState.refreshToken, "refresh-2");
  await api.fetchNotebooks();
  const status = await api.fetchNotebookKnowledgeStatus("computer-network");
  assert.equal(status.notebookId, "computer-network");
  assert.equal(status.personal_ready, false);
  assert.equal(status.embedding_ready, false);
  assert.equal(status.retrieval_ready, false);
  const ingest = await api.ingestNotebookUrls("computer-network", ["https://example.test/lesson"]);
  assert.equal(ingest.notebookId, "computer-network");
  assert.equal(ingest.successful_urls, 1);
  const upload = await api.uploadNotebookFile("computer-network", "/tmp/lesson.pdf", "lesson.pdf");
  assert.equal(upload.notebookId, "computer-network");
  assert.equal(upload.total_chunks, 3);

  await api.fetchUserProfile("u1");
  await api.updateUserProfile("u1", { display_name: "User One" });
  const userMemory = await api.fetchUserMemory("u1");
  assert.deepEqual(userMemory.weak_points, ["DDD"]);
  const mastery = await api.fetchKnowledgeMastery("u1", "computer-network", 25);
  assert.equal(mastery.user_id, "u1");
  assert.equal(mastery.items[0].knowledge_point, "DDD");
  assert.equal(mastery.items[0].mastery_level, "learning");
  const learningCenter = await api.fetchLearningCenter("u1", "computer-network");
  assert.equal(learningCenter.subject_id, "computer-network");
  assert.equal(learningCenter.facts_source, "graph");
  const latestQuiz = await api.fetchLatestQuizBundle("u1", "computer-network");
  assert.equal(latestQuiz.quiz_items[0].difficulty, "basic");
  await api.fetchPracticeRecommendations("u1", "computer-network", 6);
  const attempt = await api.submitPracticeAttempt({
    userId: "u1",
    sessionId: "s1",
    notebookId: "computer-network",
    quizItem,
    selectedOption: "A",
    clientRequestId: "taro-attempt-idempotency-1",
  });
  assert.equal(attempt.analysis_status, PRACTICE_ATTEMPT_ANALYSIS_STATUSES.QUEUED);
  assert.equal(attempt.mastery_evaluation, null);
  const { api: fallbackAttemptApi } = compileApiModule({
    [operationCall("submitPracticeAttempt")]: {
      statusCode: 200,
      data: {
        is_correct: true,
        selected_option: "A",
        correct_option: "A",
        explanation: "Correct.",
        option_rationales: { A: "Correct" },
        memory: { weak_points: [], error_count: {}, recent_topics: [] },
        mastery_evaluation: fixtureMasteryEvaluation(),
      },
    },
  });
  const fallbackAttempt = await fallbackAttemptApi.submitPracticeAttempt({
    userId: "u1",
    sessionId: "s1",
    notebookId: "computer-network",
    quizItem,
    selectedOption: "A",
  });
  assert.equal(fallbackAttempt.analysis_status, PRACTICE_ATTEMPT_ANALYSIS_STATUSES.COMPLETED);
  assert.equal(fallbackAttempt.mastery_evaluation.score_breakdown.accuracy, 1);
  const generatedPack = await api.createPracticePack({
    user_id: "u1",
    session_id: "s1",
    subject_id: "computer-network",
    request_text: "one DDD question",
  });
  assert.equal(generatedPack.items[0].difficulty, "basic");
  await api.fetchSessions("u1");
  await api.deleteSession("u1", "s1");
  const modelConfig = await api.fetchModelConfig();
  assert.equal(modelConfig.model_switching_enabled, true);
  const modelHealth = await api.fetchModelHealth("gpt-5.4");
  assert.equal(modelHealth.chat_model_ok, false);
  assert.equal(modelHealth.model_switching_enabled, true);
  assert.equal(modelHealth.supports_tool_calling, true);
  assert.equal(modelHealth.supports_structured_output, false);
  const langsmithHealth = await api.fetchLangSmithHealth();
  assert.equal(langsmithHealth.status, LANGSMITH_HEALTH_STATUSES.DISABLED);
  assert.equal(langsmithHealth.has_api_key, false);
  await api.logoutWechatMini(authState.refreshToken);

  assert.deepEqual(
    calls.map((call) => `${call.method} ${call.path}`),
    [
      operationCall("wechatMiniLogin"),
      operationCall("wechatMiniRefresh"),
      operationCall("listNotebooks"),
      operationCall("notebookKnowledgeStatus", { subject_id: "computer-network" }),
      operationCall("uploadUrls"),
      operationCall("getUserProfile", { user_id: "u1" }),
      operationCall("updateUserProfile", { user_id: "u1" }),
      operationCall("userMemory", { user_id: "u1" }),
      operationCall("knowledgeMastery", { user_id: "u1" }, { subject_id: "computer-network", limit: 25 }),
      operationCall("learningCenter", { user_id: "u1" }, { subject_id: "computer-network" }),
      operationCall("latestQuiz", { user_id: "u1" }, { subject_id: "computer-network" }),
      operationCall("practiceRecommendations", { user_id: "u1" }, { subject_id: "computer-network", limit: 6 }),
      operationCall("submitPracticeAttempt"),
      operationCall("createPracticePack"),
      operationCall("listSessions", { user_id: "u1" }),
      operationCall("deleteSession", { user_id: "u1", session_id: "s1" }),
      operationCall("getModelSettings"),
      operationCall("modelHealth", {}, { chat_model: "gpt-5.4" }),
      operationCall("langsmithHealth"),
      operationCall("wechatMiniLogout"),
    ],
  );

  assert.equal(calls[0].options.header.Authorization, undefined);
  assert.equal(calls[1].options.header.Authorization, "Bearer access-1");
  for (const call of calls.slice(2)) {
    assert.equal(
      call.options.header.Authorization,
      "Bearer access-2",
      `${call.method} ${call.path} should include the bearer token`,
    );
  }

  assert.deepEqual(plain(calls[0].options.data), {
    code: "wx-code",
    display_name: "User One",
  });
  assert.deepEqual(plain(calls[1].options.data), {
    refresh_token: "refresh-1",
  });
  assert.deepEqual(plain(calls[4].options.data), {
    subject_id: "computer-network",
    urls: ["https://example.test/lesson"],
  });
  assert.equal(uploads.length, 1);
  assert.equal(uploads[0].url, apiUrl("uploadPdf"));
  assert.equal(uploads[0].name, "file");
  assert.equal(uploads[0].filePath, "/tmp/lesson.pdf");
  assert.deepEqual(plain(uploads[0].formData), { subject_id: "computer-network" });
  assert.equal(uploads[0].header.Authorization, "Bearer access-2");
  assert.equal(calls[6].options.data.display_name, "User One");
  assert.equal(calls[12].options.data.subject_id, "computer-network");
  assert.equal(calls[12].options.data.client_request_id, "taro-attempt-idempotency-1");
  assert.equal(calls[13].options.data.request_text, "one DDD question");
  assert.deepEqual(plain(calls[19].options.data), { refresh_token: "refresh-2" });
  assert.ok(effects.some((effect) => effect[0] === "persistAuthSession"));

  console.log("Taro API cutover tests passed");
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
