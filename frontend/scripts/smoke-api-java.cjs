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
  "这段文本用于 H5 Java gateway cutover smoke 测试，长度必须足够通过 knowledge-service URL ingest 的最小正文校验。",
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
    clearTimeout,
    console,
    fetch: fetchImpl,
    module,
    exports: module.exports,
    process: { env: { NEXT_PUBLIC_API_BASE: apiBase } },
    require,
    setTimeout,
    window: {
      clearTimeout,
      setTimeout,
    },
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), "frontend-api-java-smoke.cjs"),
  });
  return module.exports;
}

function createCookieFetch() {
  const cookies = new Map();
  const requests = [];

  function splitSetCookie(value) {
    return String(value || "").split(/,(?=\s*[^;,\s]+=)/g).map((item) => item.trim()).filter(Boolean);
  }

  function storeCookies(headers) {
    const values = typeof headers.getSetCookie === "function" ? headers.getSetCookie() : [];
    const combined = headers.get("set-cookie");
    if (combined && values.length === 0) {
      values.push(...splitSetCookie(combined));
    }
    for (const value of values) {
      const pair = value.split(";")[0] || "";
      const equalsAt = pair.indexOf("=");
      if (equalsAt <= 0) continue;
      const name = pair.slice(0, equalsAt).trim();
      const cookieValue = pair.slice(equalsAt + 1).trim();
      if (!cookieValue) {
        cookies.delete(name);
      } else {
        cookies.set(name, cookieValue);
      }
    }
  }

  function cookieHeader() {
    return Array.from(cookies.entries()).map(([name, value]) => `${name}=${value}`).join("; ");
  }

  async function cookieFetch(url, init = {}) {
    const headers = new Headers(init.headers || {});
    if (cookies.size > 0 && !headers.has("Cookie")) {
      headers.set("Cookie", cookieHeader());
    }
    const operationId = assertPublicGatewayRequest(init.method || "GET", url);
    requests.push({
      operationId,
      sourcePolicy: headers.get("X-Source-Policy") || "",
      body: typeof init.body === "string" ? init.body : "",
    });
    const response = await fetch(url, { ...init, headers });
    storeCookies(response.headers);
    return response;
  }

  return { fetch: cookieFetch, requests };
}

function assertChatSourcePolicyRequest(requests, startIndex, expectedPolicy, expectedAllowWeb, label) {
  const request = requests.slice(startIndex).find((item) => item.operationId === "streamChat");
  assert.ok(request, `${label} should send a generated streamChat request`);
  assert.equal(request.sourcePolicy, expectedPolicy, `${label} should send X-Source-Policy=${expectedPolicy}`);
  const body = JSON.parse(request.body || "{}");
  assert.equal(body.allow_web, expectedAllowWeb, `${label} should preserve allow_web=${expectedAllowWeb}`);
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

async function assertUserScopedReadModelIsolation(api, userId, notebookId, suffix) {
  const mismatchedUserId = `h5-cutover-user-mismatch-${suffix}`;
  assert.notEqual(mismatchedUserId, userId, "H5 mismatched user fixture must differ from authenticated user");
  await assertRejectsForbidden(
    () => api.fetchUserMemory(mismatchedUserId),
    "H5 mismatched userMemory",
  );
  await assertRejectsForbidden(
    () => api.fetchKnowledgeMastery(mismatchedUserId, notebookId),
    "H5 mismatched knowledgeMastery",
  );
  await assertRejectsForbidden(
    () => api.fetchLearningCenter(mismatchedUserId, notebookId),
    "H5 mismatched learningCenter",
  );
  await assertRejectsForbidden(
    () => api.fetchLatestQuizBundle(mismatchedUserId, notebookId),
    "H5 mismatched latestQuiz",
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
  const mismatchedUserId = `h5-cutover-practice-mismatch-${suffix}`;
  assert.notEqual(mismatchedUserId, userId, "H5 mismatched practice user fixture must differ from authenticated user");
  await assertRejectsForbidden(
    () => api.fetchPracticeRecommendations(mismatchedUserId, notebookId, 2),
    "H5 mismatched practiceRecommendations",
  );
  await assertRejectsForbidden(
    () => api.createPracticePack({
      user_id: mismatchedUserId,
      session_id: `${sessionId}-mismatch`,
      subject_id: notebookId,
      request_text: "跨用户题包创建必须被拒绝",
    }),
    "H5 mismatched createPracticePack",
  );
  await assertRejectsForbidden(
    () => api.submitPracticeAttempt({
      user_id: mismatchedUserId,
      session_id: `${sessionId}-mismatch`,
      subject_id: notebookId,
      quiz_item: quizItem,
      selected_option: selectedOption,
      client_request_id: `h5-practice-mismatch-${sessionId}`,
    }),
    "H5 mismatched submitPracticeAttempt",
  );
}

async function rawJson(cookieFetch, method, pathName, payload) {
  const response = await cookieFetch(publicServiceUrl(pathName), {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
  const body = await response.text();
  const data = body.trim() ? JSON.parse(body) : {};
  assert.ok(response.ok, `${method} ${pathName} failed: ${response.status} ${body}`);
  return data;
}

async function rawJsonOperation(cookieFetch, operationId, payload) {
  const request = buildPublicServiceApiRequest(operationId, { body: payload });
  return rawJson(cookieFetch, request.method, request.path, request.body || {});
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
    const masteryItem = (Array.isArray(mastery) ? mastery : []).find(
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

function runChatSse(api, userId, sessionId, notebookId) {
  const events = [];
  return new Promise((resolve, reject) => {
    api.sendChatSSE(
      userId,
      "1+1等于几",
      (event) => events.push(event),
      () => resolve(events),
      reject,
      {
        allowWeb: false,
        idleTimeoutMs: 15000,
        maxConnectRetries: 0,
        notebookId,
        sessionId,
        sourcePolicy: SOURCE_POLICIES.NOTEBOOK_ONLY,
      },
    );
  });
}

function runPracticeGenerationChatSse(api, userId, sessionId, notebookId) {
  const events = [];
  return new Promise((resolve, reject) => {
    api.sendChatSSE(
      userId,
      "给我出一道 1+1 的栈练习题",
      (event) => events.push(event),
      () => resolve(events),
      reject,
      {
        allowWeb: false,
        idleTimeoutMs: 60000,
        maxConnectRetries: 0,
        notebookId,
        sessionId,
        sourcePolicy: SOURCE_POLICIES.NOTEBOOK_ONLY,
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
    const items = Array.isArray(latest.quizItems) ? latest.quizItems : [];
    if (items.some((item) => field(item, "source_type", "sourceType") === "ai_worker")) {
      assert.equal(latest.notebookId, notebookId, `${label} notebookId`);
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
      code: "smoke_forced_frontend_failure",
      error: "H5 live smoke forced this pending chat job to fail.",
      reason: "smoke_forced_frontend_failure",
      retryable: false,
      request_id: requestId || jobId,
    },
    metrics: {
      source: "h5_live_java_gateway_cutover_smoke",
      request_id: requestId || jobId,
    },
  };
  const published = await rabbitRequest("POST", rabbitExchangePublishPath("qaResult"), {
    properties: { content_type: "application/json" },
    routing_key: aiTaskRoutingKey("qaResult"),
    payload: JSON.stringify(result),
    payload_encoding: "string",
  });
  assert.equal(published.routed, true, "forced H5 failed AiTaskResult should route to qa.result");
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

async function runForcedFailedPendingChat(api, userId, sessionId, notebookId) {
  const events = [];
  const clientRequestId = `h5-forced-chat-${sessionId}`;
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
      api.sendChatSSE(
        userId,
        "今天 HTTP 最新版本是什么？",
        (event) => {
          events.push(event);
          const data = event?.data || {};
          const pendingJobId = String(data.job_id || "").trim();
          const isPendingExplanation = event.event === "explanation" && data.status === "pending" && pendingJobId;
          const isPendingStatus = event.event === "status" && data.stream_stage === "chat_async_job" && pendingJobId;
          if (!published && (isPendingExplanation || isPendingStatus)) {
            pendingSeen = true;
            published = true;
            observedJobId = pendingJobId;
            observedRequestId = data.request_id || pendingJobId;
            pendingPublishPromise = publishForcedFailedAiResult(pendingJobId, data.request_id || pendingJobId);
            pendingPublishPromise.catch(reject);
          }
        },
        () => reject(new Error("forced failed pending chat completed unexpectedly")),
        resolve,
        {
          allowWeb: true,
          idleTimeoutMs: 20000,
          maxConnectRetries: 0,
          notebookId,
          sessionId,
          clientRequestId,
          sourcePolicy: SOURCE_POLICIES.OPEN_TOOLS,
        },
      );
    });
    await pendingPublishPromise;
    assert.ok(
      ["smoke_forced_frontend_failure", "workflow_error", "model_unavailable", "timeout"].includes(error.reason),
      `H5 forced failed chat should surface durable job failure metadata, got ${error.reason}`,
    );
    assert.equal(error.receivedAnyEvent, true);
    assert.ok(pendingSeen, "H5 forced failed chat should observe a pending job before polling");
    assert.equal(error.jobId || error.job_id, observedJobId, "H5 forced failed chat should expose job id metadata");
    assert.equal(
      error.requestId || error.request_id,
      observedRequestId,
      "H5 forced failed chat should expose request id metadata",
    );
    if (error.reason === "smoke_forced_frontend_failure") {
      assert.equal(error.retryable, false, "H5 forced smoke failure metadata should preserve retryable=false");
    }
    assert.ok(
      events.some((event) => event.event === "status" && event.data?.stream_stage === "chat_async_job"),
      "H5 forced failed chat should emit async job polling status",
    );
    await assertFailedChatReplayUsesOriginalJob(
      api,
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
  api,
  userId,
  sessionId,
  notebookId,
  clientRequestId,
  expectedJobId,
  expectedRequestId,
) {
  const replayEvents = [];
  let controller;
  const replayError = await new Promise((resolve, reject) => {
    controller = api.sendChatSSE(
      userId,
      "这次重试问题体不应该绕过原来的 durable job",
      (event) => {
        replayEvents.push(event);
        const data = event?.data || {};
        const isPendingExplanation = event.event === "explanation" && data.status === "pending";
        const isPendingStatus = event.event === "status" && data.stream_stage === "chat_async_job" && data.job_id;
        if (isPendingExplanation || isPendingStatus) {
          controller?.abort();
          reject(new Error(`duplicate client_request_id created a new pending H5 job: ${data.job_id}`));
        }
      },
      () => reject(new Error("duplicate failed H5 chat replay completed unexpectedly")),
      resolve,
      {
        allowWeb: false,
        idleTimeoutMs: 8000,
        maxConnectRetries: 0,
        notebookId,
        sessionId,
        clientRequestId,
        sourcePolicy: SOURCE_POLICIES.NOTEBOOK_ONLY,
      },
    );
  });
  assert.equal(
    replayError.jobId || replayError.job_id,
    expectedJobId,
    "duplicate failed H5 chat replay should reuse original job id",
  );
  assert.equal(
    replayError.requestId || replayError.request_id,
    expectedRequestId,
    "duplicate failed H5 chat replay should reuse original request id",
  );
  assert.ok(
    replayEvents.some((event) => event.event === "error"),
    "duplicate failed H5 chat replay should surface the stored failed job through SSE",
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
  const transport = createCookieFetch();
  const api = compileApiModule(transport.fetch);
  const suffix = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  const email = `h5-cutover+${suffix}@example.com`;
  const password = "SmokeTest123!";
  const sessionId = `h5-cutover-session-${suffix}`;

  try {
    await rawJsonOperation(transport.fetch, "legacyRegister", {
      email,
      password,
      display_name: "H5 Cutover Smoke",
    });
    const login = await api.loginWithPassword(email, password);
    const userId = login.user.id;
    assert.ok(userId, "login should return user id");
    assert.equal((await api.fetchCurrentUser()).user.id, userId);
    const refreshedSession = await rawJsonOperation(transport.fetch, "refresh", {});
    assert.equal(refreshedSession.user.id, userId, "H5 cookie refresh should preserve the authenticated user");
    assert.equal((await api.fetchCurrentUser()).user.id, userId);

    const notebooks = await api.fetchNotebooks();
    assert.ok(Array.isArray(notebooks) && notebooks.length > 0, "fetchNotebooks should return notebooks");
    const notebookId = notebooks.find((item) => item.id === "data-structure")?.id || notebooks[0].id;

    const status = await api.fetchNotebookKnowledgeStatus(notebookId);
    assert.equal(status.notebookId, notebookId);
    const ingest = await api.ingestNotebookUrls(notebookId, [fixture.url]);
    assert.equal(ingest.notebookId, notebookId);
    assert.ok(ingest.successful_urls >= 1, "H5 URL ingest should report at least one successful URL");
    assert.ok(ingest.total_chunks >= 1, "H5 URL ingest should create knowledge chunks");
    const pdfUpload = await api.uploadPDFToNotebook(
      new File(
        [
          createPdfBuffer(
            "HTTP is an application layer protocol. This live H5 PDF smoke fixture contains enough text for Java PDFBox extraction and kb_chunk indexing through the gateway upload endpoint."
          ),
        ],
        `h5-cutover-${suffix}.pdf`,
        { type: "application/pdf" },
      ),
      notebookId,
    );
    assert.equal(pdfUpload.notebookId, notebookId);
    assert.ok(pdfUpload.total_chunks >= 1, "H5 PDF upload should create knowledge chunks");
    assert.ok((pdfUpload.total_pages || 0) >= 1, "H5 PDF upload should report page count");

    const profile = await api.updateUserProfile(userId, {
      display_name: "H5 Cutover Updated",
      onboarding_completed: true,
    });
    assert.equal(profile.user_id, userId);

    const memory = await api.fetchUserMemory(userId);
    assert.ok(Array.isArray(memory.weak_points), "H5 memory read model should include weak_points");
    assert.equal(typeof memory.error_count, "object", "H5 memory read model should include error_count");
    const mastery = await api.fetchKnowledgeMastery(userId, notebookId);
    assert.ok(Array.isArray(mastery), "H5 knowledge mastery read model should return an item list");

    const learningCenter = await api.fetchLearningCenter(userId, notebookId);
    assert.equal(learningCenter.user_id, userId);
    await assertUserScopedReadModelIsolation(api, userId, notebookId, suffix);

    const simpleChatStart = transport.requests.length;
    const chatEvents = await runChatSse(api, userId, sessionId, notebookId);
    assertChatSourcePolicyRequest(
      transport.requests,
      simpleChatStart,
      SOURCE_POLICIES.NOTEBOOK_ONLY,
      false,
      "H5 simple-fact live chat",
    );
    assert.ok(
      chatEvents.some((event) => event.event === "explanation" && event.data?.final_answer === "2"),
      "H5 SSE chat should return the simple-fact answer",
    );

    const practiceGenerationChatStart = transport.requests.length;
    const practiceGenerationEvents = await runPracticeGenerationChatSse(api, userId, sessionId, notebookId);
    assertChatSourcePolicyRequest(
      transport.requests,
      practiceGenerationChatStart,
      SOURCE_POLICIES.NOTEBOOK_ONLY,
      false,
      "H5 practice-generation live chat",
    );
    assertAiWorkerPracticeQuizEvent(practiceGenerationEvents, notebookId, "H5 practice-generation live chat");
    await waitForAiWorkerLatestQuiz(api, userId, notebookId, "H5 chat-generated latest quiz");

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
    const attemptClientRequestId = `h5-practice-attempt-${sessionId}`;
    const attempt = await api.submitPracticeAttempt({
      user_id: userId,
      session_id: sessionId,
      subject_id: notebookId,
      quiz_item: firstQuizItem,
      selected_option: selectedOption,
      client_request_id: attemptClientRequestId,
    });
    assert.ok(
      Object.values(PRACTICE_ATTEMPT_ANALYSIS_STATUSES).includes(attempt.analysis_status),
      "practice attempt should return a contract analysis_status",
    );
    const duplicateAttempt = await api.submitPracticeAttempt({
      user_id: userId,
      session_id: `${sessionId}-retry-body-must-not-win`,
      subject_id: notebookId,
      quiz_item: firstQuizItem,
      selected_option: selectedOption === "A" ? "B" : "A",
      client_request_id: attemptClientRequestId,
    });
    assert.equal(
      duplicateAttempt.analysis_status,
      PRACTICE_ATTEMPT_ANALYSIS_STATUSES.DUPLICATE,
      "duplicate H5 practice attempt should reuse client_request_id idempotency",
    );
    await waitForDashboardPracticeProjection(
      api,
      userId,
      notebookId,
      firstQuizItem.knowledge_point || firstQuizItem.knowledgePoint,
      "H5 dashboard refresh after practice attempt",
    );

    const latestQuiz = await api.fetchLatestQuizBundle(userId, notebookId);
    requireQuizItems(latestQuiz.quizItems, "latest quiz");
    const recommendations = await api.fetchPracticeRecommendations(userId, notebookId);
    assert.equal(recommendations.notebookId, notebookId);

    const modelConfig = await api.fetchModelConfig();
    assert.ok(modelConfig.current_model, "model config should include current_model");
    const modelHealth = await api.fetchModelHealth(modelConfig.current_model);
    assert.equal(modelHealth.chat_model, modelConfig.current_model);
    const langsmithHealth = await api.fetchLangSmithHealth();
    assert.equal(typeof langsmithHealth.status, "string", "LangSmith health should expose status");
    assert.equal(typeof langsmithHealth.has_api_key, "boolean", "LangSmith health should expose redacted key readiness");
    const forcedChatStart = transport.requests.length;
    await runForcedFailedPendingChat(api, userId, sessionId, notebookId);
    assertChatSourcePolicyRequest(
      transport.requests,
      forcedChatStart,
      SOURCE_POLICIES.OPEN_TOOLS,
      true,
      "H5 realtime pending live chat",
    );

    const sessions = await api.fetchSessions(userId);
    assert.ok(Array.isArray(sessions), "sessions should be a list");
    const deletedSession = await api.deleteSession(userId, sessionId);
    assert.ok(deletedSession.message, "H5 session delete should return a generated message response");

    console.log("H5 live Java gateway cutover smoke passed");
  } finally {
    await fixture.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
