const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");
const {
  SOURCE_POLICIES,
  buildPublicServiceApiRequest,
} = require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));

function apiUrl(operationId, params = {}) {
  return buildPublicServiceApiRequest(operationId, { pathParams: params }).path;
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
    DOMException,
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
    filename: path.join(os.tmpdir(), "frontend-api-test.cjs"),
  });
  return module.exports;
}

function sseResponse(events, status = 200) {
  const body = events
    .map((event) => `event: ${event.event}\ndata: ${JSON.stringify(event.data)}\n\n`)
    .join("");
  return new Response(body, {
    status,
    headers: { "content-type": "text/event-stream" },
  });
}

function chunkedTextResponse(chunks, status = 200) {
  const encoder = new TextEncoder();
  return new Response(
    new ReadableStream({
      start(controller) {
        chunks.forEach((chunk) => controller.enqueue(encoder.encode(chunk)));
        controller.close();
      },
    }),
    {
      status,
      headers: { "content-type": "text/event-stream" },
    },
  );
}

function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  });
}

function runChat(api, options = {}) {
  const events = [];
  return new Promise((resolve, reject) => {
    api.sendChatSSE(
      "u1",
      "解释 Java DDD",
      (event) => events.push(event),
      () => resolve(events),
      reject,
      {
        idleTimeoutMs: 0,
        notebookId: "computer-network",
        sessionId: "s1",
        ...options,
      },
    );
  });
}

async function testPendingSsePollsUntilCompleted() {
  const calls = [];
  const api = compileApiModule(async (url, init = {}) => {
    calls.push({ url, init });
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "explanation",
          data: {
            session_id: "s1",
            question_type: "concept",
            route: "explain",
            final_answer: "我正在整理答案，稍等一下就好。",
            status: "pending",
            job_id: "job-1",
            request_id: "req-1",
            retry_after_ms: 1,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-1" })) {
      return jsonResponse({
        status: "completed",
        job_id: "job-1",
        request_id: "req-1",
        retryable: false,
        retry_after_ms: 1000,
        response: {
          session_id: "s1",
          question_type: "concept",
          route: "explain",
          final_answer: "Java DDD 把业务规则放在领域层。",
          explanation: {
            topic: "DDD",
            thinking: "按分层解释",
            steps: ["领域层表达业务规则。"],
            mistakes: "",
            similar: [],
          },
          status: "completed",
          memory: { weak_points: [], error_count: {}, recent_topics: [], last_session: "" },
          quiz_items: [{ question_id: "q1", question: "DDD 的核心是什么？" }],
        },
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  const events = await runChat(api, { allowWeb: true, sourcePolicy: SOURCE_POLICIES.NOTEBOOK_ONLY });
  const chatRequest = calls.find((call) => call.url === apiUrl("streamChat"));
  assert.ok(chatRequest, "chat request should be sent");
  assert.equal(chatRequest.init.method, "POST");
  const chatBody = JSON.parse(chatRequest.init.body);
  assert.equal(chatBody.allow_web, true);
  assert.match(chatBody.client_request_id, /^h5-chat-/);
  assert.equal(chatRequest.init.headers["X-Client-Request-ID"], chatBody.client_request_id);
  assert.equal(chatRequest.init.headers["X-Request-ID"], chatBody.client_request_id);
  assert.equal(chatRequest.init.headers["X-Source-Policy"], SOURCE_POLICIES.NOTEBOOK_ONLY);
  const pollRequest = calls.find((call) => call.url === apiUrl("pollChatJob", { job_id: "job-1" }));
  assert.equal(pollRequest.init.method, "POST");
  assert.equal(pollRequest.init.headers["X-Client-Request-ID"], chatBody.client_request_id);
  assert.equal(pollRequest.init.headers["X-Request-ID"], "req-1");
  assert.equal(calls.filter((call) => call.url === apiUrl("pollChatJob", { job_id: "job-1" })).length, 1);
  assert.ok(events.some((event) => event.event === "status" && event.data.stream_stage === "chat_async_job"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.status === "pending"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer === "Java DDD 把业务规则放在领域层。"));
  assert.ok(events.some((event) => event.event === "quiz" && event.data.quiz_items.length === 1));
  assert.equal(events.at(-1).event, "done");
}

async function testPendingStatusSsePollsUntilCompleted() {
  const calls = [];
  const api = compileApiModule(async (url, init = {}) => {
    calls.push({ url, init });
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "status",
          data: {
            status: "pending",
            stream_stage: "chat_async_job",
            job_id: "job-status-pending",
            request_id: "req-status-pending",
            retry_after_ms: 1,
            retryable: true,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-status-pending" })) {
      return jsonResponse({
        status: "completed",
        job_id: "job-status-pending",
        request_id: "req-status-pending",
        retryable: false,
        retry_after_ms: 1000,
        response: {
          session_id: "s1",
          question_type: "concept",
          route: "explain",
          final_answer: "status 事件里的 pending job 会继续轮询后台任务。",
          explanation: {
            topic: "SSE pending status",
            thinking: "先捕获 status job_id",
            steps: ["客户端不必等到 explanation 才知道 job_id。"],
            mistakes: "",
            similar: [],
          },
          status: "completed",
          memory: { weak_points: [], error_count: {}, recent_topics: [], last_session: "" },
          quiz_items: [],
        },
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  const events = await runChat(api);
  const streamRequest = calls.find((call) => call.url === apiUrl("streamChat"));
  const streamBody = JSON.parse(streamRequest.init.body);
  const pollRequest = calls.find((call) => call.url === apiUrl("pollChatJob", { job_id: "job-status-pending" }));
  assert.equal(pollRequest.init.method, "POST");
  assert.equal(pollRequest.init.headers["X-Client-Request-ID"], streamBody.client_request_id);
  assert.equal(pollRequest.init.headers["X-Request-ID"], "req-status-pending");
  assert.equal(calls.filter((call) => call.url === apiUrl("pollChatJob", { job_id: "job-status-pending" })).length, 1);
  assert.ok(events.some((event) => event.event === "status" && event.data.job_id === "job-status-pending"));
  assert.ok(!events.some((event) => event.event === "explanation" && event.data.status === "pending"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer === "status 事件里的 pending job 会继续轮询后台任务。"));
  assert.equal(events.at(-1).event, "done");
}

async function testSseEventAndDataCanSplitAcrossChunks() {
  const calls = [];
  const api = compileApiModule(async (url, init = {}) => {
    calls.push({ url, init });
    if (url === apiUrl("streamChat")) {
      return chunkedTextResponse([
        "event: status\n",
        `data: ${JSON.stringify({
          status: "pending",
          stream_stage: "chat_async_job",
          job_id: "job-split-pending",
          request_id: "req-split-pending",
          retry_after_ms: 1,
          retryable: true,
        })}\n\n`,
        "event: done\n",
        `data: ${JSON.stringify({ message: "处理完成" })}\n\n`,
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-split-pending" })) {
      return jsonResponse({
        status: "completed",
        job_id: "job-split-pending",
        request_id: "req-split-pending",
        retryable: false,
        retry_after_ms: 1000,
        response: {
          session_id: "s1",
          question_type: "concept",
          route: "explain",
          final_answer: "跨 chunk 的 SSE 事件也能继续轮询后台任务。",
          explanation: {
            topic: "SSE chunk split",
            thinking: "event 和 data 分包",
            steps: ["事件名必须跨网络 chunk 保留。"],
            mistakes: "",
            similar: [],
          },
          status: "completed",
          memory: { weak_points: [], error_count: {}, recent_topics: [], last_session: "" },
          quiz_items: [],
        },
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  const events = await runChat(api);
  const pollRequest = calls.find((call) => call.url === apiUrl("pollChatJob", { job_id: "job-split-pending" }));
  assert.ok(pollRequest, "split SSE pending status should trigger job polling");
  assert.equal(pollRequest.init.method, "POST");
  assert.equal(pollRequest.init.headers["X-Request-ID"], "req-split-pending");
  assert.ok(events.some((event) => event.event === "status" && event.data.job_id === "job-split-pending"));
  assert.ok(!events.some((event) => event.event === "message" && event.data.job_id === "job-split-pending"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer === "跨 chunk 的 SSE 事件也能继续轮询后台任务。"));
  assert.equal(events.at(-1).event, "done");
}

async function testPendingSsePollFailureSurfacesJobError() {
  const api = compileApiModule(async (url) => {
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "explanation",
          data: {
            session_id: "s1",
            question_type: "concept",
            route: "explain",
            final_answer: "我正在整理答案，稍等一下就好。",
            status: "pending",
            job_id: "job-failed",
            request_id: "req-failed",
            retry_after_ms: 1,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-failed" })) {
      return jsonResponse({
        status: "failed",
        job_id: "job-failed",
        request_id: "req-failed",
        retryable: "false",
        retry_after_ms: 1000,
        error: { error: "后台任务失败", reason: "chat_job_failed", retryable: "true" },
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  await assert.rejects(
    () => runChat(api),
    (error) => {
      assert.equal(error.reason, "chat_job_failed");
      assert.equal(error.retryable, false);
      assert.equal(error.jobId, "job-failed");
      assert.equal(error.job_id, "job-failed");
      assert.equal(error.requestId, "req-failed");
      assert.equal(error.request_id, "req-failed");
      assert.equal(error.retryAfterMs, 1000);
      assert.equal(error.retry_after_ms, 1000);
      assert.match(error.message, /后台任务失败/);
      return true;
    },
  );
}

async function testPendingSsePollExpiredSurfacesServerExpiration() {
  const api = compileApiModule(async (url) => {
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "explanation",
          data: {
            session_id: "s1",
            question_type: "concept",
            route: "explain",
            final_answer: "我正在整理答案，稍等一下就好。",
            status: "pending",
            job_id: "job-expired",
            request_id: "req-expired",
            retry_after_ms: 1,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-expired" })) {
      return jsonResponse({
        status: "failed",
        job_id: "job-expired",
        request_id: "req-expired",
        retryable: false,
        retry_after_ms: 1000,
        error: {
          code: "chat_job_expired",
          error: "后台聊天任务已过期，请重新发送问题。",
          reason: "expired",
          retryable: false,
          request_id: "req-expired",
          task_id: "job-expired",
          job_id: "job-expired",
        },
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  await assert.rejects(
    () => runChat(api),
    (error) => {
      assert.equal(error.reason, "expired");
      assert.equal(error.retryable, false);
      assert.equal(error.jobId, "job-expired");
      assert.equal(error.job_id, "job-expired");
      assert.equal(error.requestId, "req-expired");
      assert.equal(error.request_id, "req-expired");
      assert.equal(error.retryAfterMs, 1000);
      assert.equal(error.retry_after_ms, 1000);
      assert.match(error.message, /任务已过期/);
      assert.match(error.message, /重新发送问题/);
      return true;
    },
  );
}

async function testPendingSseUnknownPollStatusFailsFast() {
  const api = compileApiModule(async (url) => {
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "explanation",
          data: {
            session_id: "s1",
            question_type: "concept",
            route: "explain",
            final_answer: "我正在整理答案，稍等一下就好。",
            status: "pending",
            job_id: "job-expired",
            request_id: "req-expired",
            retry_after_ms: 1,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-expired" })) {
      return jsonResponse({
        status: "expired",
        job_id: "job-expired",
        request_id: "req-expired",
        retryable: false,
        retry_after_ms: 1000,
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  await assert.rejects(
    () => runChat(api),
    (error) => {
      assert.equal(error.reason, "chat_job_status_contract_violation");
      assert.equal(error.retryable, false);
      assert.equal(error.jobId, "job-expired");
      assert.equal(error.requestId, "req-expired");
      assert.match(error.message, /non-contract status expired/);
      return true;
    },
  );
}

async function testPendingSseFallsBackToGetWhenPostPollUnavailable() {
  const calls = [];
  const api = compileApiModule(async (url, init = {}) => {
    calls.push({ url, init });
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "explanation",
          data: {
            session_id: "s1",
            question_type: "concept",
            route: "explain",
            final_answer: "我正在整理答案，稍等一下就好。",
            status: "pending",
            job_id: "job-get-fallback",
            request_id: "req-get-fallback",
            retry_after_ms: 1,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (
      url === apiUrl("pollChatJob", { job_id: "job-get-fallback" }) &&
      init.method === "POST"
    ) {
      return jsonResponse({ detail: "method_not_allowed" }, 405);
    }
    if (
      url === apiUrl("getChatJob", { job_id: "job-get-fallback" }) &&
      init.method === "GET"
    ) {
      return jsonResponse({
        status: "completed",
        job_id: "job-get-fallback",
        request_id: "req-get-fallback",
        retryable: false,
        retry_after_ms: 1000,
        response: {
          session_id: "s1",
          question_type: "concept",
          route: "explain",
          final_answer: "GET job 查询返回了后台答案。",
          explanation: {
            topic: "job polling",
            thinking: "GET fallback",
            steps: ["POST poll 不可用时读取 job 状态。"],
            mistakes: "",
            similar: [],
          },
          status: "completed",
          memory: { weak_points: [], error_count: {}, recent_topics: [], last_session: "" },
          quiz_items: [],
        },
      });
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  const events = await runChat(api);

  assert.ok(calls.some((call) => call.url === apiUrl("pollChatJob", { job_id: "job-get-fallback" }) && call.init.method === "POST"));
  assert.ok(calls.some((call) => call.url === apiUrl("getChatJob", { job_id: "job-get-fallback" }) && call.init.method === "GET"));
  const streamRequest = calls.find((call) => call.url === apiUrl("streamChat"));
  const streamBody = JSON.parse(streamRequest.init.body);
  const fallbackPostPoll = calls.find((call) => call.url === apiUrl("pollChatJob", { job_id: "job-get-fallback" }) && call.init.method === "POST");
  const fallbackGetPoll = calls.find((call) => call.url === apiUrl("getChatJob", { job_id: "job-get-fallback" }) && call.init.method === "GET");
  assert.equal(fallbackPostPoll.init.headers["X-Client-Request-ID"], streamBody.client_request_id);
  assert.equal(fallbackPostPoll.init.headers["X-Request-ID"], "req-get-fallback");
  assert.equal(fallbackGetPoll.init.headers["X-Client-Request-ID"], streamBody.client_request_id);
  assert.equal(fallbackGetPoll.init.headers["X-Request-ID"], "req-get-fallback");
  assert.ok(events.some((event) => event.event === "status" && event.data.detail.includes("已切换 GET 轮询")));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer === "GET job 查询返回了后台答案。"));
  assert.equal(events.at(-1).event, "done");
}

async function testInlineSseErrorEventSurfacesFailureMetadata() {
  const api = compileApiModule(async (url) => {
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        { event: "status", data: { message: "已接入 Java conversation-service。", session_id: "s1" } },
        {
          event: "error",
          data: {
            status: "failed",
            error: "后台任务失败",
            reason: "workflow_error",
            retryable: "false",
            job_id: "job-inline-failed",
            request_id: "req-inline-failed",
            retry_after_ms: 75,
          },
        },
      ]);
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  await assert.rejects(
    () => runChat(api),
    (error) => {
      assert.equal(error.reason, "workflow_error");
      assert.equal(error.retryable, false);
      assert.equal(error.jobId, "job-inline-failed");
      assert.equal(error.requestId, "req-inline-failed");
      assert.equal(error.retryAfterMs, 75);
      assert.equal(error.retry_after_ms, 75);
      assert.match(error.message, /后台任务失败/);
      return true;
    },
  );
}

async function testSseRejectsNonContractSuccessStatus() {
  const api = compileApiModule(async (url) => {
    if (url === apiUrl("streamChat")) {
      return sseResponse([], 201);
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  await assert.rejects(
    () => runChat(api),
    (error) => {
      assert.equal(error.reason, "chat_stream_status_contract_violation");
      assert.equal(error.retryable, false);
      assert.equal(error.statusCode, 201);
      assert.match(error.message, /Unexpected response status 201 .* expected 200/);
      return true;
    },
  );
}

async function testPendingSsePollRejectsNonContractSuccessStatus() {
  const api = compileApiModule(async (url) => {
    if (url === apiUrl("streamChat")) {
      return sseResponse([
        {
          event: "explanation",
          data: {
            session_id: "s1",
            question_type: "concept",
            route: "explain",
            final_answer: "我正在整理答案，稍等一下就好。",
            status: "pending",
            job_id: "job-non-contract-status",
            request_id: "req-non-contract-status",
            retry_after_ms: 1,
          },
        },
        { event: "done", data: { message: "处理完成" } },
      ]);
    }
    if (url === apiUrl("pollChatJob", { job_id: "job-non-contract-status" })) {
      return jsonResponse({
        status: "completed",
        job_id: "job-non-contract-status",
        request_id: "req-non-contract-status",
        retryable: false,
        retry_after_ms: 1000,
        response: { final_answer: "非契约成功码不应被接受。" },
      }, 201);
    }
    throw new Error(`unexpected fetch ${url}`);
  });

  await assert.rejects(
    () => runChat(api),
    (error) => {
      assert.equal(error.reason, "chat_job_http_status_contract_violation");
      assert.equal(error.retryable, false);
      assert.equal(error.statusCode, 201);
      assert.equal(error.jobId, "job-non-contract-status");
      assert.equal(error.requestId, "req-non-contract-status");
      assert.match(error.message, /Unexpected response status 201 .* expected 200/);
      return true;
    },
  );
}

(async () => {
  await testPendingSsePollsUntilCompleted();
  await testPendingStatusSsePollsUntilCompleted();
  await testSseEventAndDataCanSplitAcrossChunks();
  await testPendingSsePollFailureSurfacesJobError();
  await testPendingSsePollExpiredSurfacesServerExpiration();
  await testPendingSseUnknownPollStatusFailsFast();
  await testPendingSseFallsBackToGetWhenPostPollUnavailable();
  await testInlineSseErrorEventSurfacesFailureMetadata();
  await testSseRejectsNonContractSuccessStatus();
  await testPendingSsePollRejectsNonContractSuccessStatus();
  console.log("chat SSE pending polling tests passed");
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
