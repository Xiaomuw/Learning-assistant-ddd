const assert = require("node:assert/strict");
const fs = require("node:fs");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");
const {
  PUBLIC_API_OPERATIONS,
  PRACTICE_ATTEMPT_ANALYSIS_STATUSES,
  SOURCE_POLICIES,
  aiTaskExchange,
  aiTaskRoutingKey,
  buildPublicServiceApiRequest,
} = require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));
const apiBase = (process.env.JAVA_STACK_API_BASE || "http://127.0.0.1:8100/api").replace(/\/$/, "");
const publicServiceBase = publicServiceBaseFromApiBase(apiBase);
const fixtureHost = process.env.JAVA_STACK_SMOKE_FIXTURE_HOST || "host.docker.internal";
const rabbitMqManagementBase = (process.env.RABBITMQ_MANAGEMENT_BASE || "http://127.0.0.1:15672/api").replace(/\/$/, "");
const rabbitMqUser = process.env.RABBITMQ_USER || "guest";
const rabbitMqPassword = process.env.RABBITMQ_PASSWORD || "guest";
const fixtureText = [
  "HTTP 是应用层协议，采用请求响应模型。客户端发送请求，服务端返回状态码、响应头和响应体。",
  "这段文本用于 Taro Java gateway cutover smoke 测试，长度必须足够通过 knowledge-service URL ingest 的最小正文校验。",
  "导入后应该写入 Java knowledge-service 的 kb_chunk，并能在 notebook 状态里反映个人 URL 资料。",
].join("");
const publicOperationMatchers = Object.entries(PUBLIC_API_OPERATIONS).map(([operationId, operation]) => ({
  operationId,
  method: operation.method,
  path: operation.path,
  queryParameters: new Set(operation.queryParameters || []),
  pattern: publicPathPattern(operation.path),
}));

function publicPathPattern(template) {
  const segments = template.split("/").map((segment) => {
    if (!segment) return "";
    if (/^\{[^}]+}$/.test(segment)) return "[^/]+";
    return segment.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  });
  return new RegExp(`^${segments.join("/")}$`);
}

function assertPublicGatewayRequest(method, url) {
  const parsed = new URL(url);
  const base = new URL(apiBase);
  assert.equal(parsed.origin, base.origin, `gateway request origin should match JAVA_STACK_API_BASE: ${url}`);
  const basePath = base.pathname.replace(/\/$/, "");
  assert.ok(parsed.pathname.startsWith(`${basePath}/`) || parsed.pathname === basePath, `gateway request must stay under ${basePath}: ${url}`);
  const publicPath = parsed.pathname.slice(basePath.length) || "/";
  const requestMethod = String(method || "GET").toUpperCase();
  const matched = publicOperationMatchers.find((operation) => operation.method === requestMethod && operation.pattern.test(publicPath));
  assert.ok(matched, `gateway request must match public OpenAPI operation: ${requestMethod} ${publicPath}`);
  for (const key of parsed.searchParams.keys()) {
    assert.ok(
      matched.queryParameters.has(key),
      `${matched.operationId} does not declare query parameter ${key} for ${requestMethod} ${publicPath}`,
    );
  }
  return matched.operationId;
}

function createPdfBuffer(text) {
  const escapedText = text
    .replace(/\\/g, "\\\\")
    .replace(/\(/g, "\\(")
    .replace(/\)/g, "\\)");
  const stream = `BT /F1 12 Tf 72 720 Td (${escapedText}) Tj ET`;
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
    "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    `<< /Length ${Buffer.byteLength(stream, "latin1")} >>\nstream\n${stream}\nendstream`,
  ];
  let pdf = "%PDF-1.4\n";
  const offsets = [0];
  for (let index = 0; index < objects.length; index += 1) {
    offsets.push(Buffer.byteLength(pdf, "latin1"));
    pdf += `${index + 1} 0 obj\n${objects[index]}\nendobj\n`;
  }
  const xrefOffset = Buffer.byteLength(pdf, "latin1");
  pdf += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`;
  for (let index = 1; index < offsets.length; index += 1) {
    pdf += `${String(offsets[index]).padStart(10, "0")} 00000 n \n`;
  }
  pdf += `trailer\n<< /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${xrefOffset}\n%%EOF\n`;
  return Buffer.from(pdf, "latin1");
}

function normalizePath(pathName) {
  return pathName.startsWith("/") ? pathName : `/${pathName}`;
}

function publicServiceBaseFromApiBase(value) {
  const parsed = new URL(value);
  parsed.search = "";
  parsed.hash = "";
  const pathName = parsed.pathname.replace(/\/$/, "");
  parsed.pathname = pathName.endsWith("/api") ? pathName.slice(0, -4) || "/" : pathName || "/";
  return parsed.toString().replace(/\/$/, "");
}

function publicServiceUrl(pathName) {
  return `${publicServiceBase}${normalizePath(pathName)}`;
}

function fixtureAuthStore() {
  const state = {
    accessToken: "",
    refreshToken: "",
    user: null,
  };
  return {
    state,
    module: {
      clearAuthSession: () => {
        state.accessToken = "";
        state.refreshToken = "";
        state.user = null;
      },
      getAccessToken: () => state.accessToken,
      getAuthUser: () => state.user,
      getRefreshToken: () => state.refreshToken,
      isAccessTokenExpired: () => false,
      persistAuthSession: (payload) => {
        state.accessToken = payload.access_token;
        state.refreshToken = payload.refresh_token;
        state.user = payload.user;
      },
      updateAuthTokens: (payload) => {
        state.accessToken = payload.access_token;
        state.refreshToken = payload.refresh_token;
      },
    },
  };
}

function createApiTransport() {
  class ApiTransportError extends Error {}
  const requests = [];

  async function callApiTransport(pathName, options = {}) {
    const method = options.method || "GET";
    const headers = new Headers(options.header || {});
    const hasBody = options.data !== undefined && options.data !== null;
    const url = `${apiBase}${normalizePath(pathName)}`;
    const operationId = assertPublicGatewayRequest(method, url);
    requests.push({
      operationId,
      sourcePolicy: headers.get("X-Source-Policy") || "",
      body: options.data,
    });
    const response = await fetch(url, {
      method,
      headers,
      body: hasBody ? JSON.stringify(options.data) : undefined,
    });
    const body = await response.text();
    let data = {};
    if (body.trim()) {
      data = JSON.parse(body);
    }
    return {
      statusCode: response.status,
      data,
      header: Object.fromEntries(response.headers.entries()),
      errMsg: response.ok ? "request:ok" : `request:fail ${response.status}`,
    };
  }
  return {
    API_BASE: apiBase,
    ApiTransportError,
    callApiTransport,
    isContainerTransportEnabled: () => true,
    requests,
  };
}

function assertChatSourcePolicyRequest(requests, startIndex, expectedPolicy, expectedAllowWeb, label) {
  const request = requests.slice(startIndex).find((item) => item.operationId === "chatSync");
  assert.ok(request, `${label} should send a generated chatSync request`);
  assert.equal(request.sourcePolicy, expectedPolicy, `${label} should send X-Source-Policy=${expectedPolicy}`);
  assert.equal(request.body?.allow_web, expectedAllowWeb, `${label} should preserve allow_web=${expectedAllowWeb}`);
}

async function rawPublicJson(operationId, options = {}) {
  const request = buildPublicServiceApiRequest(operationId, {
    pathParams: options.pathParams || {},
    query: options.query || {},
    body: options.body,
  });
  const url = publicServiceUrl(request.path);
  assertPublicGatewayRequest(request.method, url);
  const headers = new Headers({ Accept: "application/json" });
  if (request.body !== undefined) {
    headers.set("Content-Type", "application/json");
  }
  if (options.bearerToken) {
    headers.set("Authorization", `Bearer ${options.bearerToken}`);
  }
  const response = await fetch(url, {
    method: request.method,
    headers,
    body: request.body !== undefined ? JSON.stringify(request.body) : undefined,
  });
  const text = await response.text();
  const data = text.trim() ? JSON.parse(text) : {};
  const expectedStatus = options.expectedStatus ?? 200;
  assert.equal(response.status, expectedStatus, `${operationId} should return ${expectedStatus}: ${text}`);
  return data;
}

async function assertStandardBearerRefreshAndLogout(suffix) {
  const login = await rawPublicJson("wechatMiniLogin", {
    body: {
      code: `weapp-cutover-bearer-${suffix}`,
      display_name: "WeApp Bearer Cutover Smoke",
    },
  });
  const userId = login?.user?.id;
  assert.ok(userId, "standard bearer auth fixture should return user id");
  const firstRefreshToken = login?.refresh_token;
  assert.ok(firstRefreshToken, "standard bearer auth fixture should return refresh token");

  const refreshed = await rawPublicJson("refresh", { bearerToken: firstRefreshToken });
  assert.equal(refreshed?.user?.id, userId, "standard bearer refresh should preserve user id");
  const rotatedRefreshToken = refreshed?.refresh_token;
  assert.ok(rotatedRefreshToken, "standard bearer refresh should rotate refresh token");

  const loggedOut = await rawPublicJson("logout", { bearerToken: rotatedRefreshToken });
  assert.ok(loggedOut?.message, "standard bearer logout should return a message");
  await rawPublicJson("refresh", { bearerToken: rotatedRefreshToken, expectedStatus: 401 });
}

function assertNotFoundEnvelope(payload, label) {
  assert.equal(payload?.reason, "not_found", `${label} should return not_found reason`);
  assert.equal(payload?.code, "not_found", `${label} should return not_found code`);
}

async function assertRejectsForbidden(action, label) {
  try {
    await action();
  } catch (error) {
    assert.match(
      String(error?.message || error),
      /forbidden|不能访问其他用户/,
      `${label} should expose forbidden error`,
    );
    return;
  }
  assert.fail(`${label} should reject mismatched authenticated user`);
}

async function assertPersonalNotebookCrossUserIsolation({ notebookId, fixtureUrl, suffix }) {
  const other = compileModules();
  const login = await other.api.loginWithWechatCode(
    `weapp-cutover-notebook-other-${suffix}`,
    "WeApp Notebook Isolation Smoke",
  );
  const otherUserId = login?.user?.id;
  assert.ok(otherUserId, "Taro cross-user notebook fixture should return user id");

  const otherNotebooks = await other.api.fetchNotebooks();
  assert.ok(Array.isArray(otherNotebooks), "Taro cross-user fetchNotebooks should return a list");
  assert.ok(
    !otherNotebooks.some((item) => item?.id === notebookId),
    "Taro personal notebook must not appear in another user's list",
  );

  const crossUserGet = await rawPublicJson("getNotebook", {
    pathParams: { subject_id: notebookId },
    bearerToken: login.access_token,
    expectedStatus: 404,
  });
  assertNotFoundEnvelope(crossUserGet, "Taro cross-user getNotebook");

  const crossUserUpdate = await rawPublicJson("updateNotebook", {
    pathParams: { subject_id: notebookId },
    bearerToken: login.access_token,
    body: {
      name: "Cross User Mutation Must Fail",
      icon: "book",
      description: "Taro smoke verifies another user cannot mutate this notebook.",
    },
    expectedStatus: 404,
  });
  assertNotFoundEnvelope(crossUserUpdate, "Taro cross-user updateNotebook");

  const crossUserIngest = await rawPublicJson("uploadUrls", {
    bearerToken: login.access_token,
    body: { subject_id: notebookId, urls: [fixtureUrl] },
    expectedStatus: 404,
  });
  assertNotFoundEnvelope(crossUserIngest, "Taro cross-user uploadUrls");
}

async function assertUserScopedReadModelIsolation(api, userId, notebookId, suffix) {
  const mismatchedUserId = `weapp-cutover-user-mismatch-${suffix}`;
  assert.notEqual(mismatchedUserId, userId, "Taro mismatched user fixture must differ from authenticated user");
  await assertRejectsForbidden(
    () => api.fetchUserMemory(mismatchedUserId),
    "Taro mismatched userMemory",
  );
  await assertRejectsForbidden(
    () => api.fetchKnowledgeMastery(mismatchedUserId, notebookId),
    "Taro mismatched knowledgeMastery",
  );
  await assertRejectsForbidden(
    () => api.fetchLearningCenter(mismatchedUserId, notebookId),
    "Taro mismatched learningCenter",
  );
  await assertRejectsForbidden(
    () => api.fetchLatestQuizBundle(mismatchedUserId, notebookId),
    "Taro mismatched latestQuiz",
  );
}

async function assertPracticeUserScopedWriteIsolation(
  api,
  userId,
  notebookId,
  sessionId,
  quizItem,
  selectedOption,
  suffix,
) {
  const mismatchedUserId = `weapp-cutover-practice-mismatch-${suffix}`;
  assert.notEqual(mismatchedUserId, userId, "Taro mismatched practice user fixture must differ from authenticated user");
  await assertRejectsForbidden(
    () => api.fetchPracticeRecommendations(mismatchedUserId, notebookId, 2),
    "Taro mismatched practiceRecommendations",
  );
  await assertRejectsForbidden(
    () => api.createPracticePack({
      user_id: mismatchedUserId,
      session_id: `${sessionId}-mismatch`,
      subject_id: notebookId,
      request_text: "跨用户题包创建必须被拒绝",
    }),
    "Taro mismatched createPracticePack",
  );
  await assertRejectsForbidden(
    () => api.submitPracticeAttempt({
      userId: mismatchedUserId,
      sessionId: `${sessionId}-mismatch`,
      notebookId,
      quizItem,
      selectedOption,
      clientRequestId: `taro-practice-mismatch-${sessionId}`,
    }),
    "Taro mismatched submitPracticeAttempt",
  );
}

function compileTsModule(relativePath, requireImpl, sandboxExtras = {}) {
  const source = fs.readFileSync(path.join(root, relativePath), "utf8");
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2020,
      esModuleInterop: true,
    },
  });
  const module = { exports: {} };
  const sandbox = {
    clearTimeout,
    Headers,
    setTimeout,
    TextDecoder,
    URLSearchParams,
    console,
    module,
    exports: module.exports,
    require: requireImpl,
    ...sandboxExtras,
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), `weapp-${path.basename(relativePath)}-java-smoke.cjs`),
  });
  return module.exports;
}

function compileModules() {
  const auth = fixtureAuthStore();
  const apiTransport = createApiTransport();
  const taro = {
    __esModule: true,
    default: {
      reLaunch: () => undefined,
      uploadFile: async (options) => {
        const body = new FormData();
        for (const [key, value] of Object.entries(options.formData || {})) {
          body.append(key, String(value));
        }
        body.append(
          options.name || "file",
          new Blob([fs.readFileSync(options.filePath)], { type: "application/pdf" }),
          options.fileName || path.basename(options.filePath),
        );
        assertPublicGatewayRequest("POST", options.url);
        const response = await fetch(options.url, {
          method: "POST",
          headers: new Headers(options.header || {}),
          body,
        });
        return {
          statusCode: response.status,
          data: await response.text(),
          header: Object.fromEntries(response.headers.entries()),
          errMsg: response.ok ? "uploadFile:ok" : `uploadFile:fail ${response.status}`,
        };
      },
    },
  };
  const modules = {};

  function requireImpl(specifier) {
    if (specifier === "@tarojs/taro") {
      return taro;
    }
    if (specifier === "@/store/auth") {
      return auth.module;
    }
    if (specifier === "@/services/api-transport") {
      return apiTransport;
    }
    if (specifier === "@/types/api") {
      return { DEFAULT_NOTEBOOK_ID: "data-structure" };
    }
    if (specifier === "@/services/api") {
      return modules.api;
    }
    if (specifier === "@/services/chat-stream-core") {
      return modules.chatStreamCore;
    }
    if (specifier === "../../../contracts/generated/typescript/runtime") {
      return require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));
    }
    return require(specifier);
  }

  modules.chatStreamCore = compileTsModule("src/services/chat-stream-core.ts", requireImpl);
  modules.api = compileTsModule("src/services/api.ts", requireImpl);
  modules.chatStream = compileTsModule("src/services/chat-stream.ts", requireImpl, {
    process: { env: { TARO_APP_API_BASE: apiBase } },
  });

  return {
    api: modules.api,
    chatStream: modules.chatStream,
    authState: auth.state,
    transportRequests: apiTransport.requests,
  };
}

function requireQuizItems(items, label) {
  assert.ok(Array.isArray(items) && items.length > 0, `${label} should include quiz items`);
  const first = items[0];
  assert.equal(typeof first.question, "string", `${label} first item question`);
  assert.ok(first.correct_option || first.correctOption, `${label} first item correct option`);
  return first;
}

function field(payload, ...keys) {
  if (!payload || typeof payload !== "object") return undefined;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(payload, key)) {
      return payload[key];
    }
  }
  return undefined;
}

function assertAiWorkerQuizItemMetadata(items, notebookId, label) {
  requireQuizItems(items, label);
  for (const [index, item] of items.entries()) {
    assert.equal(field(item, "subject_id", "subjectId"), notebookId, `${label} quiz item ${index} subject_id`);
    assert.equal(field(item, "notebook_id", "notebookId"), notebookId, `${label} quiz item ${index} notebook_id`);
    assert.equal(field(item, "source_type", "sourceType"), "ai_worker", `${label} quiz item ${index} source_type`);
    assert.equal(
      field(item, "source_name", "sourceName"),
      "QuestionGenerationGraph",
      `${label} quiz item ${index} source_name`,
    );
  }
}

function learningCenterConcepts(payload) {
  const concepts = [];
  for (const subject of Array.isArray(payload?.subjects) ? payload.subjects : []) {
    for (const chapter of Array.isArray(subject?.chapters) ? subject.chapters : []) {
      for (const topic of Array.isArray(chapter?.topics) ? chapter.topics : []) {
        if (Array.isArray(topic?.concepts)) {
          concepts.push(...topic.concepts);
        }
      }
    }
  }
  return concepts;
}

function hasLearningCenterConcept(payload, notebookId, knowledgePoint) {
  return learningCenterConcepts(payload).some((concept) => (
    field(concept, "subject_id", "subjectId") === notebookId
    && (
      field(concept, "concept_name", "conceptName") === knowledgePoint
      || field(concept, "concept_id", "conceptId") === knowledgePoint
    )
  ));
}

async function waitForDashboardPracticeProjection(api, userId, notebookId, knowledgePoint, label) {
  let last = {};
  for (let attempt = 0; attempt < 12; attempt += 1) {
    const memory = await api.fetchUserMemory(userId);
    const mastery = await api.fetchKnowledgeMastery(userId, notebookId);
    const learningCenter = await api.fetchLearningCenter(userId, notebookId);
    const masteryItems = Array.isArray(mastery?.items) ? mastery.items : [];
    const masteryItem = masteryItems.find(
      (item) => field(item, "knowledge_point", "knowledgePoint") === knowledgePoint,
    );
    last = { memory, mastery, learningCenter };
    if (
      masteryItem
      && Number(field(masteryItem, "attempt_count", "attemptCount") || 0) >= 1
      && Number(field(masteryItem, "correct_count", "correctCount") || 0) >= 1
      && Array.isArray(memory.recent_topics)
      && memory.recent_topics.includes(knowledgePoint)
      && hasLearningCenterConcept(learningCenter, notebookId, knowledgePoint)
    ) {
      assert.equal(learningCenter.user_id, userId, `${label} learning-center user_id`);
      assert.equal(learningCenter.subject_id, notebookId, `${label} learning-center subject_id`);
      return { memory, masteryItem, learningCenter };
    }
    await sleep(500);
  }
  throw new Error(`${label} dashboard refresh should project practice attempt: ${JSON.stringify(last)}`);
}

function runChatStream(chatStream, payload) {
  const events = [];
  return new Promise((resolve, reject) => {
    chatStream.sendChatStream(
      payload,
      {
        idleTimeoutMs: 15000,
        onEvent: (event) => events.push(event),
        onDone: () => resolve(events),
        onError: reject,
      },
    );
  });
}

function assertAiWorkerPracticeQuizEvent(events, notebookId, label) {
  const quizEvent = events.find(
    (event) => event.event === "quiz" && Array.isArray(event.data?.quiz_items) && event.data.quiz_items.length > 0,
  );
  assert.ok(quizEvent, `${label} should emit a quiz event from chat-routed practice_generation`);
  const quizRequest = quizEvent.data?.quiz_request || {};
  assert.equal(field(quizRequest, "subject_id", "subjectId"), notebookId, `${label} quiz_request subject_id`);
  assert.equal(field(quizRequest, "notebook_id", "notebookId"), notebookId, `${label} quiz_request notebook_id`);
  assertAiWorkerQuizItemMetadata(quizEvent.data.quiz_items, notebookId, label);
}

async function waitForAiWorkerLatestQuiz(api, userId, notebookId, label) {
  let latest = null;
  for (let attempt = 0; attempt < 12; attempt += 1) {
    latest = await api.fetchLatestQuizBundle(userId, notebookId);
    const items = Array.isArray(latest.quiz_items) ? latest.quiz_items : [];
    if (items.some((item) => field(item, "source_type", "sourceType") === "ai_worker")) {
      assert.equal(latest.subject_id, notebookId, `${label} subject_id`);
      assertAiWorkerQuizItemMetadata(items, notebookId, label);
      return latest;
    }
    await sleep(500);
  }
  throw new Error(`${label} should be persisted as latest quiz from AI Worker: ${JSON.stringify(latest)}`);
}

async function rabbitRequest(method, pathName, payload) {
  const headers = {
    Authorization: `Basic ${Buffer.from(`${rabbitMqUser}:${rabbitMqPassword}`).toString("base64")}`,
    Accept: "application/json",
  };
  const init = { method, headers };
  if (payload !== undefined) {
    headers["Content-Type"] = "application/json";
    init.body = JSON.stringify(payload);
  }
  const response = await fetch(`${rabbitMqManagementBase}${pathName}`, init);
  const body = await response.text();
  const data = body.trim() ? JSON.parse(body) : {};
  assert.ok(response.ok, `${method} ${pathName} failed: ${response.status} ${body}`);
  return data;
}

function rabbitExchangePublishPath(channelName) {
  return `/exchanges/%2F/${encodeURIComponent(aiTaskExchange(channelName))}/publish`;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function aiTaskRequestQueueName(channelName) {
  return `ai.${aiTaskRoutingKey(channelName)}`;
}

async function updateAiRequestBinding(channelName, queueEnvVar, bind) {
  const exchange = encodeURIComponent(aiTaskExchange(channelName));
  const routingKey = aiTaskRoutingKey(channelName);
  const queueName = process.env[queueEnvVar] || aiTaskRequestQueueName(channelName);
  const queue = encodeURIComponent(queueName);
  const routing = encodeURIComponent(routingKey);
  if (bind) {
    await rabbitRequest("POST", `/bindings/%2F/e/${exchange}/q/${queue}`, {
      routing_key: routingKey,
      arguments: {},
    });
    return;
  }
  try {
    await rabbitRequest("DELETE", `/bindings/%2F/e/${exchange}/q/${queue}/${routing}`);
  } catch (error) {
    if (!String(error?.message || error).includes("404")) {
      throw error;
    }
  }
}

async function pauseQaRequestRouting() {
  await updateAiRequestBinding("qaRequest", "JAVA_STACK_QA_REQUEST_QUEUE", false);
}

async function resumeQaRequestRouting() {
  await updateAiRequestBinding("qaRequest", "JAVA_STACK_QA_REQUEST_QUEUE", true);
}

async function publishForcedFailedAiResult(jobId, requestId) {
  const result = {
    task_id: jobId,
    status: "failed",
    final_response: {},
    quiz_items: [],
    learning_events: [],
    tool_invocation_trace: {},
    evidence_refs: [],
    external_evidence_judgement: {},
    error: {
      code: "smoke_forced_weapp_failure",
      error: "Taro live smoke forced this pending chat job to fail.",
      reason: "smoke_forced_weapp_failure",
      retryable: false,
      request_id: requestId || jobId,
    },
    metrics: {
      source: "taro_live_java_gateway_cutover_smoke",
      request_id: requestId || jobId,
    },
  };
  const published = await rabbitRequest("POST", rabbitExchangePublishPath("qaResult"), {
    properties: { content_type: "application/json" },
    routing_key: aiTaskRoutingKey("qaResult"),
    payload: JSON.stringify(result),
    payload_encoding: "string",
  });
  assert.equal(published.routed, true, "forced Taro failed AiTaskResult should route to qa.result");
}

async function publishForcedFailedAiResultUntilStopped(jobId, requestId, stopPublishing, publishErrors) {
  const deadline = Date.now() + 4000;
  while (!stopPublishing.stopped && Date.now() < deadline) {
    try {
      await publishForcedFailedAiResult(jobId, requestId);
    } catch (error) {
      publishErrors.push(String(error?.message || error));
    }
    await sleep(10);
  }
}

async function runForcedFailedPendingChat(chatStream, userId, sessionId, notebookId) {
  const events = [];
  const clientRequestId = `weapp-forced-chat-${sessionId}`;
  let pendingSeen = false;
  let published = false;
  let observedJobId = "";
  let observedRequestId = "";
  let pendingPublishPromise = Promise.resolve();
  const stopPublishing = { stopped: false };
  const publishErrors = [];
  let backgroundPublishPromise = Promise.resolve();

  await pauseQaRequestRouting();
  try {
    backgroundPublishPromise = publishForcedFailedAiResultUntilStopped(
      clientRequestId,
      clientRequestId,
      stopPublishing,
      publishErrors,
    );
    const error = await new Promise((resolve, reject) => {
      chatStream.sendChatStream(
        {
          user_id: userId,
          session_id: sessionId,
          subject_id: notebookId,
          question: "今天 HTTP 最新版本是什么？",
          allow_web: true,
          client_request_id: clientRequestId,
          source_policy: SOURCE_POLICIES.OPEN_TOOLS,
        },
        {
          idleTimeoutMs: 20000,
          onEvent: (event) => {
            events.push(event);
            const data = event?.data || {};
            if (!published && event.event === "status" && data.stream_stage === "chat_async_job" && data.job_id) {
              pendingSeen = true;
              published = true;
              observedJobId = data.job_id;
              observedRequestId = data.request_id || data.job_id;
              pendingPublishPromise = publishForcedFailedAiResult(data.job_id, data.request_id || data.job_id);
              pendingPublishPromise.catch(reject);
            }
          },
          onDone: () => reject(new Error("forced failed pending chat completed unexpectedly")),
          onError: resolve,
        },
      );
    });
    await pendingPublishPromise;
    assert.ok(pendingSeen, "Taro forced failed chat should observe a pending job before polling");
    assert.match(String(error?.message || error), /forced|失败|未能完成|暂时不可用|超时/);
    assert.match(
      String(error?.reason || ""),
      /smoke_forced_weapp_failure|workflow_error|model_unavailable|timeout|chat_job_failed/,
      "Taro forced failed chat should expose Java job failure reason metadata",
    );
    assert.equal(error?.jobId || error?.job_id, observedJobId, "Taro forced failed chat should expose job id metadata");
    assert.equal(
      error?.requestId || error?.request_id,
      observedRequestId,
      "Taro forced failed chat should expose request id metadata",
    );
    if (error?.reason === "smoke_forced_weapp_failure") {
      assert.equal(error.retryable, false, "Taro forced smoke failure metadata should preserve retryable=false");
    }
    assert.ok(
      events.some((event) => event.event === "stream_diagnostics" && event.data?.transport === "cloud_container_sync"),
      "Taro forced failed chat should use the cloud_container_sync transport",
    );
    assert.ok(
      events.some((event) => event.event === "status" && event.data?.stream_stage === "chat_async_job"),
      "Taro forced failed chat should emit async job polling status",
    );
    await assertFailedChatReplayUsesOriginalJob(
      chatStream,
      userId,
      sessionId,
      notebookId,
      clientRequestId,
      observedJobId,
      observedRequestId,
    );
  } finally {
    stopPublishing.stopped = true;
    await backgroundPublishPromise;
    await resumeQaRequestRouting();
  }
}

async function assertFailedChatReplayUsesOriginalJob(
  chatStream,
  userId,
  sessionId,
  notebookId,
  clientRequestId,
  expectedJobId,
  expectedRequestId,
) {
  const replayEvents = [];
  let task;
  const replayError = await new Promise((resolve, reject) => {
    task = chatStream.sendChatStream(
      {
        user_id: userId,
        session_id: sessionId,
        subject_id: notebookId,
        question: "这次重试问题体不应该绕过原来的 durable job",
        allow_web: false,
        client_request_id: clientRequestId,
        source_policy: SOURCE_POLICIES.NOTEBOOK_ONLY,
      },
      {
        idleTimeoutMs: 8000,
        onEvent: (event) => {
          replayEvents.push(event);
          const data = event?.data || {};
          if (event.event === "status" && data.stream_stage === "chat_async_job" && data.job_id) {
            task?.abort();
            reject(new Error(`duplicate client_request_id created a new pending Taro job: ${data.job_id}`));
          }
        },
        onDone: () => reject(new Error("duplicate failed Taro chat replay completed unexpectedly")),
        onError: resolve,
      },
    );
  });
  assert.equal(
    replayError?.jobId || replayError?.job_id,
    expectedJobId,
    "duplicate failed Taro chat replay should reuse original job id",
  );
  assert.equal(
    replayError?.requestId || replayError?.request_id,
    expectedRequestId,
    "duplicate failed Taro chat replay should reuse original request id",
  );
  assert.ok(
    replayEvents.some((event) => event.event === "stream_diagnostics" && event.data?.transport === "cloud_container_sync"),
    "duplicate failed Taro chat replay should still use the cloud_container_sync adapter path",
  );
}

function startFixtureServer() {
  const server = http.createServer((request, response) => {
    if (request.url !== "/fixture") {
      response.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      response.end("not found");
      return;
    }
    response.writeHead(200, { "Content-Type": "text/html; charset=utf-8" });
    response.end(`<html><body><article><h1>HTTP Smoke Fixture</h1><p>${fixtureText}</p></article></body></html>`);
  });
  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "0.0.0.0", () => {
      server.off("error", reject);
      resolve({
        close: () => new Promise((done) => server.close(done)),
        url: `http://${fixtureHost}:${server.address().port}/fixture`,
      });
    });
  });
}

(async () => {
  const fixture = await startFixtureServer();
  const { api, chatStream, authState, transportRequests } = compileModules();
  const suffix = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  const sessionId = `weapp-cutover-session-${suffix}`;
  const pdfPath = path.join(os.tmpdir(), `weapp-cutover-${suffix}.pdf`);

  try {
    fs.writeFileSync(
      pdfPath,
      createPdfBuffer(
        "HTTP is an application layer protocol. This live Taro PDF smoke fixture contains enough text for Java PDFBox extraction and kb_chunk indexing through the gateway upload endpoint."
      ),
    );

    const login = await api.loginWithWechatCode(`weapp-cutover-${suffix}`, "WeApp Cutover Smoke");
    const userId = login.user.id;
    assert.ok(userId, "wechat mini login should return user id");
    assert.equal(authState.accessToken, login.access_token);
    assert.equal(await api.refreshAuthSession(), true, "wechat mini refresh should succeed through the Java gateway");
    assert.ok(authState.accessToken, "wechat mini refresh should keep an access token");
    assert.ok(authState.refreshToken, "wechat mini refresh should keep a refresh token");
    assert.equal((await api.fetchCurrentUser()).user.id, userId);
    await assertStandardBearerRefreshAndLogout(suffix);

    const notebooks = await api.fetchNotebooks();
    assert.ok(Array.isArray(notebooks) && notebooks.length > 0, "fetchNotebooks should return notebooks");
    const notebookId = notebooks.find((item) => item.id === "data-structure")?.id || notebooks[0].id;
    const status = await api.fetchNotebookKnowledgeStatus(notebookId);
    assert.equal(status.notebookId, notebookId);
    const ingest = await api.ingestNotebookUrls(notebookId, [fixture.url]);
    assert.equal(ingest.notebookId, notebookId);
    assert.ok(ingest.successful_urls >= 1, "Taro URL ingest should report at least one successful URL");
    assert.ok(ingest.total_chunks >= 1, "Taro URL ingest should create knowledge chunks");
    const pdfUpload = await api.uploadNotebookFile(notebookId, pdfPath, path.basename(pdfPath));
    assert.equal(pdfUpload.notebookId, notebookId);
    assert.ok(pdfUpload.total_chunks >= 1, "Taro PDF upload should create knowledge chunks");
    assert.ok((pdfUpload.total_pages || 0) >= 1, "Taro PDF upload should report page count");

    const profile = await api.updateUserProfile(userId, {
      display_name: "WeApp Cutover Updated",
      onboarding_completed: true,
    });
    assert.equal(profile.user_id, userId);

    const memory = await api.fetchUserMemory(userId);
    assert.ok(Array.isArray(memory.weak_points), "Taro memory read model should include weak_points");
    assert.equal(typeof memory.error_count, "object", "Taro memory read model should include error_count");
    const mastery = await api.fetchKnowledgeMastery(userId, notebookId);
    assert.equal(mastery.user_id, userId);
    assert.ok(Array.isArray(mastery.items), "Taro knowledge mastery read model should include items");

    const learningCenter = await api.fetchLearningCenter(userId, notebookId);
    assert.equal(learningCenter.user_id, userId);
    await assertUserScopedReadModelIsolation(api, userId, notebookId, suffix);

    const simpleChatStart = transportRequests.length;
    const chatEvents = await runChatStream(chatStream, {
      user_id: userId,
      session_id: sessionId,
      subject_id: notebookId,
      question: "1+1等于几",
      allow_web: false,
      source_policy: SOURCE_POLICIES.NOTEBOOK_ONLY,
    });
    assertChatSourcePolicyRequest(
      transportRequests,
      simpleChatStart,
      SOURCE_POLICIES.NOTEBOOK_ONLY,
      false,
      "Taro simple-fact live chat",
    );
    assert.ok(
      chatEvents.some((event) => event.event === "explanation" && String(event.data?.final_answer || "").includes("2")),
      "Taro chat stream sync fallback should return simple-fact answer",
    );
    assert.ok(
      chatEvents.some((event) => event.event === "stream_diagnostics" && event.data?.transport === "cloud_container_sync"),
      "Taro chat stream live smoke should exercise the sync fallback transport",
    );

    const practiceGenerationChatStart = transportRequests.length;
    const practiceGenerationEvents = await runChatStream(chatStream, {
      user_id: userId,
      session_id: sessionId,
      subject_id: notebookId,
      question: "给我出一道 1+1 的栈练习题",
      allow_web: false,
      source_policy: SOURCE_POLICIES.NOTEBOOK_ONLY,
    });
    assertChatSourcePolicyRequest(
      transportRequests,
      practiceGenerationChatStart,
      SOURCE_POLICIES.NOTEBOOK_ONLY,
      false,
      "Taro practice-generation live chat",
    );
    assertAiWorkerPracticeQuizEvent(practiceGenerationEvents, notebookId, "Taro practice-generation live chat");
    await waitForAiWorkerLatestQuiz(api, userId, notebookId, "Taro chat-generated latest quiz");

    const pack = await api.createPracticePack({
      user_id: userId,
      session_id: sessionId,
      subject_id: notebookId,
      request_text: "生成一道栈的选择题",
    });
    const firstQuizItem = requireQuizItems(pack.items, "practice pack");
    const selectedOption = firstQuizItem.correct_option || firstQuizItem.correctOption || "A";
    await assertPracticeUserScopedWriteIsolation(
      api,
      userId,
      notebookId,
      sessionId,
      firstQuizItem,
      selectedOption,
      suffix,
    );
    const attemptClientRequestId = `taro-practice-attempt-${sessionId}`;
    const attempt = await api.submitPracticeAttempt({
      userId,
      sessionId,
      notebookId,
      quizItem: firstQuizItem,
      selectedOption,
      clientRequestId: attemptClientRequestId,
    });
    assert.ok(
      Object.values(PRACTICE_ATTEMPT_ANALYSIS_STATUSES).includes(attempt.analysis_status),
      "practice attempt should return a contract analysis_status",
    );
    const duplicateAttempt = await api.submitPracticeAttempt({
      userId,
      sessionId: `${sessionId}-retry-body-must-not-win`,
      notebookId,
      quizItem: firstQuizItem,
      selectedOption: selectedOption === "A" ? "B" : "A",
      clientRequestId: attemptClientRequestId,
    });
    assert.equal(
      duplicateAttempt.analysis_status,
      PRACTICE_ATTEMPT_ANALYSIS_STATUSES.DUPLICATE,
      "duplicate Taro practice attempt should reuse client_request_id idempotency",
    );
    await waitForDashboardPracticeProjection(
      api,
      userId,
      notebookId,
      firstQuizItem.knowledge_point || firstQuizItem.knowledgePoint,
      "Taro dashboard refresh after practice attempt",
    );

    const latestQuiz = await api.fetchLatestQuizBundle(userId, notebookId);
    requireQuizItems(latestQuiz.quiz_items, "latest quiz");
    const recommendations = await api.fetchPracticeRecommendations(userId, notebookId);
    assert.equal(recommendations.subject_id, notebookId);

    const modelConfig = await api.fetchModelConfig();
    assert.ok(modelConfig.current_model, "model config should include current_model");
    const modelHealth = await api.fetchModelHealth(modelConfig.current_model);
    assert.equal(modelHealth.chat_model, modelConfig.current_model);
    const langsmithHealth = await api.fetchLangSmithHealth();
    assert.equal(typeof langsmithHealth.status, "string", "LangSmith health should expose status");
    assert.equal(typeof langsmithHealth.has_api_key, "boolean", "LangSmith health should expose redacted key readiness");
    const forcedChatStart = transportRequests.length;
    await runForcedFailedPendingChat(chatStream, userId, sessionId, notebookId);
    assertChatSourcePolicyRequest(
      transportRequests,
      forcedChatStart,
      SOURCE_POLICIES.OPEN_TOOLS,
      true,
      "Taro realtime pending live chat",
    );

    const sessions = await api.fetchSessions(userId);
    assert.ok(Array.isArray(sessions), "sessions should be a list");
    const deletedSession = await api.deleteSession(userId, sessionId);
    assert.ok(deletedSession.message, "Taro session delete should return a generated message response");
    await api.logoutWechatMini(authState.refreshToken || login.refresh_token);

    console.log("Taro live Java gateway cutover smoke passed");
  } finally {
    fs.rmSync(pdfPath, { force: true });
    await fixture.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
