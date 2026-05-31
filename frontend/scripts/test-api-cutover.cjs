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

function apiUrl(operationId, params = {}, query = {}) {
  return buildPublicServiceApiRequest(operationId, { pathParams: params, query }).path;
}

function operationCall(operationId, params = {}, query = {}) {
  const request = buildPublicServiceApiRequest(operationId, { pathParams: params, query });
  return `${request.method} ${request.path}`;
}

function aiResultPublishPath(channelName) {
  return `/exchanges/%2F/${encodeURIComponent(aiTaskExchange(channelName))}/publish`;
}

function compileApiModule(fetchImpl) {
  const source = fs.readFileSync(path.join(root, "lib/api.ts"), "utf8");
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2022,
    },
  });
  const module = { exports: {} };
  const sandbox = {
    AbortController,
    Blob,
    DOMException,
    File,
    FormData,
    Headers,
    ReadableStream,
    Response,
    TextDecoder,
    URLSearchParams,
    console,
    fetch: fetchImpl,
    module,
    exports: module.exports,
    process: { env: { NEXT_PUBLIC_API_BASE: "/api" } },
    require,
    window: {
      clearTimeout: clearImmediate,
      setTimeout(callback) {
        return setImmediate(callback);
      },
    },
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), "frontend-api-cutover-test.cjs"),
  });
  return module.exports;
}

function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  });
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

function createCutoverFetch(calls) {
  let listNotebooksAttempts = 0;
  return async (url, init = {}) => {
    const method = init.method || "GET";
    calls.push({ url, init, method });
    switch (`${method} ${url}`) {
      case operationCall("login"):
      case operationCall("changePassword"):
      case operationCall("refresh"):
      case operationCall("me"):
        return jsonResponse({
          user: {
            id: "u1",
            email: "u1@example.test",
            display_name: "User One",
            status: USER_STATUSES.ACTIVE,
          },
        });
      case operationCall("completeRegister"):
        return jsonResponse({
          user: {
            id: "u1",
            email: "u1@example.test",
            display_name: "User One",
            status: USER_STATUSES.ACTIVE,
          },
        }, 201);
      case operationCall("sendRegisterCode"):
        return jsonResponse({
          message: "code sent",
          expires_in_seconds: 600,
          resend_after_seconds: 60,
        });
      case operationCall("logout"):
        return jsonResponse({ message: "ok" });
      case operationCall("listNotebooks"):
        listNotebooksAttempts += 1;
        if (listNotebooksAttempts === 1) {
          return jsonResponse({ detail: "access token expired" }, 401);
        }
        return jsonResponse([]);
      case operationCall("notebookKnowledgeStatus", { subject_id: "computer-network" }):
        return jsonResponse({
          subject_id: "computer-network",
          collection_name: "computer-network",
          doc_count: 1,
          chapter_count: 1,
          url_count: 0,
          pdf_count: 0,
          personal_ready: "0",
          embedding_ready: "false",
        });
      case operationCall("uploadUrls"):
        return jsonResponse({
          total_urls: 1,
          successful_urls: 1,
          total_chunks: 2,
          subject_id: "computer-network",
          message: "queued",
        });
      case operationCall("uploadPdf"):
        return jsonResponse({
          filename: "lesson.pdf",
          total_pages: 1,
          total_chunks: 2,
          subject_id: "computer-network",
          message: "uploaded",
        });
      case operationCall("getUserProfile", { user_id: "u1" }):
      case operationCall("updateUserProfile", { user_id: "u1" }):
        return jsonResponse({
          user_id: "u1",
          display_name: "User One",
          agent_style_name: "coach",
          agent_style_prompt: "Be concise.",
          onboarding_completed: true,
        });
      case operationCall("userMemory", { user_id: "u1" }):
        return jsonResponse({
          weak_points: ["DDD"],
          error_count: { DDD: 1 },
          recent_topics: ["DDD"],
          last_session: "s1",
        });
      case operationCall("knowledgeMastery", { user_id: "u1" }, { subject_id: "computer-network", limit: 25 }):
        return jsonResponse({
          user_id: "u1",
          subject_id: "computer-network",
          items: [fixtureMasteryItem()],
        });
      case operationCall("learningCenter", { user_id: "u1" }, { subject_id: "computer-network" }):
        return jsonResponse({
          user_id: "u1",
          subject_id: "computer-network",
          subjects: [],
          next_move: null,
          facts_source: "graph",
        });
      case operationCall("latestQuiz", { user_id: "u1" }, { subject_id: "computer-network" }):
        return jsonResponse({
          session_id: "s1",
          subject_id: "computer-network",
          quiz_items: [fixtureQuizItem()],
        });
      case operationCall("practiceRecommendations", { user_id: "u1" }, { subject_id: "computer-network", limit: 6 }):
        return jsonResponse({ subject_id: "computer-network", items: [] });
      case operationCall("submitPracticeAttempt"):
        return jsonResponse({
          is_correct: true,
          selected_option: "A",
          correct_option: "A",
          explanation: "Correct.",
          option_rationales: { A: "Correct" },
          memory: { weak_points: [], error_count: {}, recent_topics: [] },
          mastery_evaluation: { status: "queued" },
          analysis_status: PRACTICE_ATTEMPT_ANALYSIS_STATUSES.QUEUED,
        });
      case operationCall("createPracticePack"):
        return jsonResponse({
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
            clarification_reason: null,
            recommended_options: [],
            custom_input_placeholder: null,
            reason: "test",
          },
          items: [fixtureQuizItem()],
        });
      case operationCall("listSessions", { user_id: "u1" }):
        return jsonResponse([
          {
            id: "s1",
            subject_id: "computer-network",
            title: "DDD",
            messages: [],
            updated_at: "2026-05-17T00:00:00Z",
          },
        ]);
      case operationCall("deleteSession", { user_id: "u1", session_id: "s1" }):
        return jsonResponse({ message: "deleted" });
      case operationCall("getModelSettings"):
      case operationCall("modelHealth", {}, { chat_model: "gpt-5.4" }):
        return jsonResponse({
          chat_model: "gpt-5.4",
          chat_model_ok: "false",
          model_switching_enabled: "true",
          supports_tool_calling: "1",
          supports_structured_output: "0",
        });
      case operationCall("langsmithHealth"):
        return jsonResponse({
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
        });
      default:
        throw new Error(`unexpected fetch ${method} ${url}`);
    }
  };
}

function requestBody(call) {
  return JSON.parse(call.init.body || "{}");
}

async function assertPublicErrorMessage(payload, expectedMessage) {
  const api = compileApiModule(async (url, init = {}) => {
    const method = init.method || "GET";
    if (`${method} ${url}` === operationCall("modelHealth")) {
      return jsonResponse(payload, 503);
    }
    throw new Error(`unexpected error-test fetch ${method} ${url}`);
  });

  await assert.rejects(
    () => api.fetchModelHealth(),
    (error) => {
      assert.equal(error.message, expectedMessage);
      return true;
    },
  );
}

(async () => {
  assert.equal(aiTaskRoutingKey("qaResult"), "qa.result");
  assert.equal(aiResultPublishPath("qaResult"), "/exchanges/%2F/learning.ai/publish");
  {
    const api = compileApiModule(async () => {
      throw new Error("boolean helper test should not call fetch");
    });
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
  assert.equal(internalVectorRequest.operationId, "searchAiWorkerPgvector");
  assert.equal(internalVectorRequest.method, INTERNAL_API_OPERATIONS.searchAiWorkerPgvector.method);
  assert.equal(internalVectorRequest.body, undefined);
  const internalMasteryRequest = buildInternalApiRequest("startMasteryEvaluation", {
    body: {
      user_id: "u1",
      notebook_id: "computer-network",
      client_request_id: "frontend-internal-contract-test",
      payload: { learning_events: [] },
    },
  });
  assert.equal(internalMasteryRequest.method, INTERNAL_API_OPERATIONS.startMasteryEvaluation.method);
  assert.equal(internalMasteryRequest.path, buildInternalApiPath("startMasteryEvaluation"));
  assert.equal(internalMasteryRequest.body.client_request_id, "frontend-internal-contract-test");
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

  const calls = [];
  const api = compileApiModule(createCutoverFetch(calls));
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

  await api.loginWithPassword("u1@example.test", "secret-pass");
  const registerCode = await api.sendRegisterCode("u1@example.test");
  assert.equal(registerCode.resend_after_seconds, 60);
  await api.completeRegisterWithPassword("u1@example.test", "123456", "secret-pass", "User One");
  await api.fetchCurrentUser();
  await api.fetchNotebooks();
  await api.changePasswordWithCurrentSession("secret-pass", "secret-pass-2");
  await api.logoutSession();
  const status = await api.fetchNotebookKnowledgeStatus("computer-network");
  assert.equal(status.notebookId, "computer-network");
  assert.equal(status.personal_ready, false);
  assert.equal(status.embedding_ready, false);
  assert.equal(status.retrieval_ready, false);

  await api.ingestNotebookUrls("computer-network", ["https://example.test/lesson"]);
  const upload = await api.uploadPDFToNotebook(new File(["pdf"], "lesson.pdf", { type: "application/pdf" }), "computer-network");
  assert.equal(upload.notebookId, "computer-network");
  await api.fetchUserProfile("u1");
  await api.updateUserProfile("u1", { display_name: "User One" });
  const userMemory = await api.fetchUserMemory("u1");
  assert.deepEqual(userMemory.weak_points, ["DDD"]);
  const mastery = await api.fetchKnowledgeMastery("u1", "computer-network", 25);
  assert.equal(mastery[0].knowledge_point, "DDD");
  assert.equal(mastery[0].mastery_level, "learning");
  const learningCenter = await api.fetchLearningCenter("u1", "computer-network");
  assert.equal(learningCenter.subject_id, "computer-network");
  assert.equal(learningCenter.facts_source, "graph");
  const latestQuiz = await api.fetchLatestQuizBundle("u1", "computer-network");
  assert.equal(latestQuiz.notebookId, "computer-network");
  assert.equal(latestQuiz.quizItems[0].difficulty, "basic");
  await api.fetchPracticeRecommendations("u1", "computer-network", 6);
  const attempt = await api.submitPracticeAttempt({
    user_id: "u1",
    session_id: "s1",
    subject_id: "computer-network",
    quiz_item: quizItem,
    selected_option: "A",
    client_request_id: "h5-attempt-idempotency-1",
  });
  assert.equal(attempt.analysis_status, PRACTICE_ATTEMPT_ANALYSIS_STATUSES.QUEUED);
  assert.equal(attempt.mastery_evaluation, null);
  const fallbackAttemptApi = compileApiModule(async (url, init = {}) => {
    const method = init.method || "GET";
    if (`${method} ${url}` === operationCall("submitPracticeAttempt")) {
      return jsonResponse({
        is_correct: true,
        selected_option: "A",
        correct_option: "A",
        explanation: "Correct.",
        option_rationales: { A: "Correct" },
        memory: { weak_points: [], error_count: {}, recent_topics: [] },
        mastery_evaluation: fixtureMasteryEvaluation(),
      });
    }
    throw new Error(`unexpected fallback attempt fetch ${method} ${url}`);
  });
  const fallbackAttempt = await fallbackAttemptApi.submitPracticeAttempt({
    user_id: "u1",
    session_id: "s1",
    subject_id: "computer-network",
    quiz_item: quizItem,
    selected_option: "A",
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
  const sessions = await api.fetchSessions("u1");
  assert.equal(sessions[0].id, "s1");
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

  assert.deepEqual(
    calls.map((call) => `${call.method} ${call.url}`),
    [
      operationCall("login"),
      operationCall("sendRegisterCode"),
      operationCall("completeRegister"),
      operationCall("me"),
      operationCall("listNotebooks"),
      operationCall("refresh"),
      operationCall("listNotebooks"),
      operationCall("changePassword"),
      operationCall("logout"),
      operationCall("notebookKnowledgeStatus", { subject_id: "computer-network" }),
      operationCall("uploadUrls"),
      operationCall("uploadPdf"),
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
    ],
  );

  for (const call of calls) {
    assert.equal(call.init.credentials, "include", `${call.method} ${call.url} should include cookies`);
  }

  assert.deepEqual(requestBody(calls[0]), {
    email: "u1@example.test",
    password: "secret-pass",
  });
  assert.deepEqual(requestBody(calls[1]), { email: "u1@example.test" });
  assert.deepEqual(requestBody(calls[2]), {
    email: "u1@example.test",
    code: "123456",
    password: "secret-pass",
    display_name: "User One",
  });
  assert.deepEqual(requestBody(calls[5]), {});
  assert.deepEqual(requestBody(calls[7]), {
    current_password: "secret-pass",
    new_password: "secret-pass-2",
  });
  assert.deepEqual(requestBody(calls[10]), {
    subject_id: "computer-network",
    urls: ["https://example.test/lesson"],
  });
  assert.equal(calls[11].init.body instanceof FormData, true);
  assert.equal(requestBody(calls[13]).display_name, "User One");
  assert.equal(requestBody(calls[19]).subject_id, "computer-network");
  assert.equal(requestBody(calls[19]).client_request_id, "h5-attempt-idempotency-1");
  assert.equal(requestBody(calls[20]).request_text, "one DDD question");

  console.log("H5 API cutover tests passed");
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
