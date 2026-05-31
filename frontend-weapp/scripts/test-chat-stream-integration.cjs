const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");
const {
  SOURCE_POLICIES,
  buildPublicApiRequest,
  buildPublicServiceApiRequest,
} = require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));

function operationPath(operationId, params = {}) {
  return buildPublicApiRequest(operationId, { pathParams: params }).path;
}

function apiUrl(operationId, params = {}) {
  return buildPublicServiceApiRequest(operationId, { pathParams: params }).path;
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
    console,
    module,
    exports: module.exports,
    process: { env: { TARO_APP_API_BASE: "/api" } },
    require: requireImpl,
    setTimeout,
    TextDecoder,
    URLSearchParams,
    ...sandboxExtras,
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), `weapp-${path.basename(relativePath)}-integration.cjs`),
  });
  return module.exports;
}

class TestApiTransportError extends Error {
  constructor(message, diagnostics = {}) {
    super(message);
    this.diagnostics = {
      requestId: "",
      clientRequestId: "",
      callId: "",
      ...diagnostics,
    };
  }
}

function buildChatStreamModule(callApiTransport, options = {}) {
  const apiTransport = {
    ApiTransportError: TestApiTransportError,
    callApiTransport,
    isContainerTransportEnabled: () => options.containerEnabled ?? true,
  };
  const modules = {};
  function requireImpl(specifier) {
    if (specifier === "@tarojs/taro") {
      return {
        __esModule: true,
        default: {
          reLaunch: () => undefined,
          request: options.taroRequest || (() => {
            throw new Error("unexpected Taro.request call");
          }),
        },
      };
    }
    if (specifier === "@/store/auth") {
      return {
        clearAuthSession: () => undefined,
        getAccessToken: () => "access-1",
      };
    }
    if (specifier === "@/services/api") {
      return {
        API_BASE: "/api",
        refreshAuthSession: async () => false,
      };
    }
    if (specifier === "@/services/api-transport") {
      return apiTransport;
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
  return compileTsModule("src/services/chat-stream.ts", requireImpl);
}

function runChatStream(chatStream, payload) {
  const events = [];
  return new Promise((resolve, reject) => {
    chatStream.sendChatStream(
      payload,
      {
        idleTimeoutMs: 1000,
        onEvent: (event) => events.push(event),
        onDone: () => resolve(events),
        onError: reject,
      },
    );
  });
}

function chunkedSseRequest(events, requests = [], statusCode = 200) {
  const chunks = events.map((event) => `event: ${event.event}\ndata: ${JSON.stringify(event.data)}\n\n`);
  return chunkedRawSseRequest(chunks, requests, statusCode);
}

function chunkedRawSseRequest(chunks, requests = [], statusCode = 200) {
  return (options) => {
    requests.push(options);
    const chunkCallbacks = [];
    let aborted = false;
    return {
      onChunkReceived(callback) {
        chunkCallbacks.push(callback);
      },
      abort() {
        aborted = true;
      },
      then(onFulfilled, onRejected) {
        return Promise.resolve()
          .then(() => {
            const encoder = new TextEncoder();
            for (const raw of chunks) {
              if (aborted) break;
              const encoded = encoder.encode(raw);
              const buffer = encoded.buffer.slice(encoded.byteOffset, encoded.byteOffset + encoded.byteLength);
              chunkCallbacks.forEach((callback) => callback({ data: buffer }));
            }
            return { statusCode, data: "" };
          })
          .then(onFulfilled, onRejected);
      },
    };
  };
}

function fixtureQuizItem() {
  return {
    question_id: "q1",
    question: "DDD 的核心是什么？",
    options: [
      { key: "A", text: "领域建模" },
      { key: "B", text: "随机分层" },
    ],
    correct_option: "A",
    explanation: "DDD 强调领域模型。",
    option_rationales: { A: "正确", B: "错误" },
    knowledge_point: "DDD",
  };
}

function plain(value) {
  return JSON.parse(JSON.stringify(value));
}

async function testPendingJobPollsUntilCompleted() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "pending",
          job_id: "job-1",
          request_id: "req-1",
          retry_after_ms: 1,
        },
        clientRequestId: "client-1",
      };
    }
    if (pathname === operationPath("pollChatJob", { job_id: "job-1" })) {
      return {
        statusCode: 200,
        data: {
          status: "completed",
          job_id: "job-1",
          request_id: "req-1",
          retry_after_ms: 500,
          response: {
            session_id: "s1",
            status: "completed",
            question_type: "concept",
            route: "qa",
            final_answer: "Java DDD 把业务规则放在领域层。",
            explanation: {
              topic: "DDD",
              steps: ["领域层表达业务规则。"],
            },
            quiz_items: [fixtureQuizItem()],
            memory: { weak_points: [], error_count: {}, recent_topics: [] },
          },
        },
        requestId: "req-1",
        clientRequestId: "client-1",
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
    thinking_mode: true,
    allow_web: true,
    source_policy: SOURCE_POLICIES.NOTEBOOK_ONLY,
  });

  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("chatSync"),
    operationPath("pollChatJob", { job_id: "job-1" }),
  ]);
  assert.equal(calls[0].options.method, "POST");
  assert.equal(calls[0].options.header.Authorization, "Bearer access-1");
  assert.equal(calls[0].options.header["X-Source-Policy"], SOURCE_POLICIES.NOTEBOOK_ONLY);
  const chatSyncBody = plain(calls[0].options.data);
  assert.match(chatSyncBody.client_request_id, /^weapp-chat-/);
  assert.equal(calls[0].options.header["X-Client-Request-ID"], chatSyncBody.client_request_id);
  assert.equal(calls[0].options.header["X-Request-ID"], chatSyncBody.client_request_id);
  assert.deepEqual(chatSyncBody, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
    thinking_mode: true,
    allow_web: true,
    client_request_id: chatSyncBody.client_request_id,
  });
  assert.equal(calls[1].options.method, "POST");
  assert.equal(calls[1].options.data, undefined);
  assert.equal(calls[1].options.header.Authorization, "Bearer access-1");
  assert.equal(calls[1].options.header["X-Client-Request-ID"], chatSyncBody.client_request_id);
  assert.equal(calls[1].options.header["X-Request-ID"], "req-1");
  assert.ok(events.some((event) => event.event === "stream_diagnostics" && event.data.transport === "cloud_container_sync"));
  assert.ok(events.some((event) => event.event === "status" && event.data.stream_stage === "chat_async_job"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer.includes("Java DDD")));
  assert.ok(events.some((event) => event.event === "quiz" && event.data.quiz_items.length === 1));
  assert.ok(events.some((event) => event.event === "memory"));
  assert.equal(events.at(-1).event, "done");
}

async function testPendingJobPollFallsBackToGetWhenPostPollUnavailable() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "pending",
          job_id: "job-get-fallback",
          request_id: "req-get-fallback",
          retry_after_ms: 1,
        },
        requestId: "req-get-fallback",
        clientRequestId: "client-get-fallback",
      };
    }
    if (pathname === operationPath("pollChatJob", { job_id: "job-get-fallback" })) {
      return {
        statusCode: 405,
        data: { detail: "method_not_allowed" },
        requestId: "req-get-fallback-post",
        clientRequestId: "client-get-fallback",
      };
    }
    if (pathname === operationPath("getChatJob", { job_id: "job-get-fallback" })) {
      return {
        statusCode: 200,
        data: {
          status: "completed",
          job_id: "job-get-fallback",
          request_id: "req-get-fallback",
          retry_after_ms: 500,
          response: {
            session_id: "s1",
            status: "completed",
            question_type: "concept",
            route: "qa",
            final_answer: "GET job 查询返回了后台答案。",
            explanation: {
              topic: "job polling",
              steps: ["POST poll 不可用时读取 job 状态。"],
            },
            quiz_items: [],
            memory: { weak_points: [], error_count: {}, recent_topics: [] },
          },
        },
        requestId: "req-get-fallback",
        clientRequestId: "client-get-fallback",
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
  });

  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("chatSync"),
    operationPath("pollChatJob", { job_id: "job-get-fallback" }),
    operationPath("getChatJob", { job_id: "job-get-fallback" }),
  ]);
  assert.equal(calls[1].options.method, "POST");
  assert.equal(calls[2].options.method, "GET");
  assert.equal(calls[2].options.data, undefined);
  assert.equal(calls[2].options.header.Authorization, "Bearer access-1");
  const chatSyncBody = plain(calls[0].options.data);
  assert.equal(calls[1].options.header["X-Client-Request-ID"], chatSyncBody.client_request_id);
  assert.equal(calls[1].options.header["X-Request-ID"], "req-get-fallback");
  assert.equal(calls[2].options.header["X-Client-Request-ID"], chatSyncBody.client_request_id);
  assert.equal(calls[2].options.header["X-Request-ID"], "req-get-fallback-post");
  assert.ok(events.some((event) => event.event === "status" && event.data.detail.includes("已切换 GET 轮询")));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer === "GET job 查询返回了后台答案。"));
  assert.equal(events.at(-1).event, "done");
}

async function testPendingJobPollFailureSurfacesJobError() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "pending",
          job_id: "job-failed",
          request_id: "req-failed",
          retry_after_ms: 1,
        },
      };
    }
    if (pathname === operationPath("pollChatJob", { job_id: "job-failed" })) {
      return {
        statusCode: 200,
        data: {
          status: "failed",
          job_id: "job-failed",
          request_id: "req-failed",
          retryable: "false",
          retry_after_ms: 1000,
          error: { error: "后台任务失败", reason: "chat_job_failed", retryable: "true" },
        },
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "详细解释 Java DDD",
      subject_id: "data-structure",
    }),
    (error) => {
      assert.match(error.message, /后台任务失败/);
      assert.equal(error.reason, "chat_job_failed");
      assert.equal(error.retryable, false);
      assert.equal(error.jobId, "job-failed");
      assert.equal(error.job_id, "job-failed");
      assert.equal(error.requestId, "req-failed");
      assert.equal(error.request_id, "req-failed");
      assert.equal(error.retryAfterMs, 1000);
      assert.equal(error.retry_after_ms, 1000);
      return true;
    },
  );
  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("chatSync"),
    operationPath("pollChatJob", { job_id: "job-failed" }),
  ]);
}

async function testPendingJobPollExpiredSurfacesServerExpiration() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "pending",
          job_id: "job-expired",
          request_id: "req-expired",
          retry_after_ms: 1,
        },
      };
    }
    if (pathname === operationPath("pollChatJob", { job_id: "job-expired" })) {
      return {
        statusCode: 200,
        data: {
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
        },
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "详细解释 Java DDD",
      subject_id: "data-structure",
    }),
    (error) => {
      assert.match(error.message, /后台聊天任务已过期/);
      assert.equal(error.reason, "expired");
      assert.equal(error.retryable, false);
      assert.equal(error.jobId, "job-expired");
      assert.equal(error.job_id, "job-expired");
      assert.equal(error.requestId, "req-expired");
      assert.equal(error.request_id, "req-expired");
      assert.equal(error.retryAfterMs, 1000);
      assert.equal(error.retry_after_ms, 1000);
      return true;
    },
  );
  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("chatSync"),
    operationPath("pollChatJob", { job_id: "job-expired" }),
  ]);
}

async function testPendingJobPollTransportErrorRetriesWithContractPath() {
  const calls = [];
  let pollAttempts = 0;
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "pending",
          job_id: "job-poll-retry",
          request_id: "req-poll-retry",
          retry_after_ms: 1,
        },
      };
    }
    if (pathname === operationPath("pollChatJob", { job_id: "job-poll-retry" })) {
      pollAttempts += 1;
      if (pollAttempts === 1) {
        throw new TestApiTransportError("transient poll transport error", {
          requestId: "req-poll-transport-error",
          clientRequestId: "client-poll-transport-error",
          callId: "call-poll-transport-error",
        });
      }
      return {
        statusCode: 200,
        data: {
          status: "completed",
          job_id: "job-poll-retry",
          request_id: "req-poll-retry",
          retry_after_ms: 500,
          response: {
            session_id: "s1",
            status: "completed",
            question_type: "concept",
            route: "qa",
            final_answer: "轮询临时失败后继续按契约路径完成。",
            explanation: {
              topic: "poll retry",
              steps: ["transport error 不代表后台 job 不存在。"],
            },
          },
        },
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
  });

  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("chatSync"),
    operationPath("pollChatJob", { job_id: "job-poll-retry" }),
    operationPath("pollChatJob", { job_id: "job-poll-retry" }),
  ]);
  assert.ok(events.some((event) => event.event === "status" && /轮询暂时失败/.test(event.data.detail)));
  assert.ok(!events.some((event) => event.event === "status" && /未接入后端/.test(event.data.detail)));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer.includes("继续按契约路径完成")));
  assert.equal(events.at(-1).event, "done");
}

async function testChunkedCompletedStreamUsesDirectSseWithoutSyncFallback() {
  const requests = [];
  const chatStream = buildChatStreamModule(
    async () => {
      throw new Error("sync fallback should not be called for completed chunked SSE");
    },
    {
      containerEnabled: false,
      taroRequest: chunkedSseRequest(
        [
          {
            event: "answer_delta",
            data: {
              delta: "领域层表达业务规则。",
              session_id: "s1",
              streaming_mode: "synthetic"
            },
          },
          {
            event: "explanation",
            data: {
              status: "completed",
              session_id: "s1",
              question_type: "concept",
              route: "qa",
              final_answer: "直连 chunked SSE 已完成回答。",
            },
          },
          {
            event: "done",
            data: { message: "处理完成" },
          },
        ],
        requests,
      ),
    },
  );

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
    allow_web: false,
    source_policy: SOURCE_POLICIES.NOTEBOOK_ONLY,
  });

  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
  assert.equal(requests[0].method, "POST");
  assert.equal(requests[0].url, apiUrl("streamChat"));
  assert.match(requests[0].data.client_request_id, /^weapp-chat-/);
  assert.equal(requests[0].header["X-Client-Request-ID"], requests[0].data.client_request_id);
  assert.equal(requests[0].header["X-Request-ID"], requests[0].data.client_request_id);
  assert.equal(requests[0].header["X-Source-Policy"], SOURCE_POLICIES.NOTEBOOK_ONLY);
  assert.ok(events.some((event) => event.event === "stream_diagnostics" && event.data.transport === "chunked"));
  assert.ok(events.some((event) => event.event === "answer_delta" && event.data.delta.includes("领域层")));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer.includes("chunked SSE 已完成")));
  assert.equal(events.filter((event) => event.event === "done").length, 1);
}

async function testChunkedPendingJobPollsUntilCompleted() {
  const calls = [];
  const requests = [];
  const chatStream = buildChatStreamModule(
    async (pathname, options = {}) => {
      calls.push({ pathname, options });
      if (pathname === operationPath("pollChatJob", { job_id: "job-chunked-pending" })) {
        return {
          statusCode: 200,
          data: {
            status: "completed",
            job_id: "job-chunked-pending",
            request_id: "req-chunked-pending",
            retry_after_ms: 500,
            response: {
              session_id: "s1",
              status: "completed",
              question_type: "concept",
              route: "qa",
              final_answer: "直连 chunked SSE pending 会继续轮询后台任务。",
              explanation: {
                topic: "SSE pending",
                steps: ["pending 事件不是最终答案。"],
              },
            },
          },
          requestId: "req-chunked-pending",
          clientRequestId: "client-chunked-pending",
          callId: "call-chunked-pending",
        };
      }
      throw new Error(`unexpected call ${pathname}`);
    },
    {
      containerEnabled: false,
      taroRequest: chunkedSseRequest(
        [
          {
            event: "explanation",
            data: {
              status: "pending",
              job_id: "job-chunked-pending",
              request_id: "req-chunked-pending",
              retry_after_ms: 1,
              final_answer: "后台任务已创建，正在处理。",
            },
          },
          {
            event: "done",
            data: { message: "处理完成" },
          },
        ],
        requests,
      ),
    },
  );

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
    allow_web: true,
  });

  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
  assert.equal(requests[0].url, apiUrl("streamChat"));
  assert.match(requests[0].data.client_request_id, /^weapp-chat-/);
  assert.equal(requests[0].header["X-Client-Request-ID"], requests[0].data.client_request_id);
  assert.equal(requests[0].header["X-Request-ID"], requests[0].data.client_request_id);
  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("pollChatJob", { job_id: "job-chunked-pending" }),
  ]);
  assert.equal(calls[0].options.method, "POST");
  assert.equal(calls[0].options.header.Authorization, "Bearer access-1");
  assert.ok(events.some((event) => event.event === "status" && event.data.stream_stage === "chat_async_job"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.job_id === "job-chunked-pending"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer.includes("继续轮询后台任务")));
  assert.equal(events.filter((event) => event.event === "done").length, 1);
  assert.equal(events.at(-1).event, "done");
}

async function testChunkedPendingStatusEventPollsUntilCompleted() {
  const calls = [];
  const requests = [];
  const chatStream = buildChatStreamModule(
    async (pathname, options = {}) => {
      calls.push({ pathname, options });
      if (pathname === operationPath("pollChatJob", { job_id: "job-chunked-status-pending" })) {
        return {
          statusCode: 200,
          data: {
            status: "completed",
            job_id: "job-chunked-status-pending",
            request_id: "req-chunked-status-pending",
            retry_after_ms: 500,
            response: {
              session_id: "s1",
              status: "completed",
              question_type: "concept",
              route: "qa",
              final_answer: "status 事件里的 pending job 会继续轮询后台任务。",
              explanation: {
                topic: "SSE pending status",
                steps: ["客户端不必等到 explanation 才知道 job_id。"],
              },
            },
          },
          requestId: "req-chunked-status-pending",
          clientRequestId: "client-chunked-status-pending",
          callId: "call-chunked-status-pending",
        };
      }
      throw new Error(`unexpected call ${pathname}`);
    },
    {
      containerEnabled: false,
      taroRequest: chunkedSseRequest(
        [
          {
            event: "status",
            data: {
              status: "pending",
              stream_stage: "chat_async_job",
              job_id: "job-chunked-status-pending",
              request_id: "req-chunked-status-pending",
              retry_after_ms: 1,
              retryable: true,
            },
          },
          {
            event: "done",
            data: { message: "处理完成" },
          },
        ],
        requests,
      ),
    },
  );

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
    allow_web: true,
  });

  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
  assert.equal(requests[0].url, apiUrl("streamChat"));
  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("pollChatJob", { job_id: "job-chunked-status-pending" }),
  ]);
  assert.equal(calls[0].options.method, "POST");
  assert.equal(calls[0].options.header.Authorization, "Bearer access-1");
  assert.equal(calls[0].options.header["X-Request-ID"], "req-chunked-status-pending");
  assert.ok(events.some((event) => event.event === "status" && event.data.job_id === "job-chunked-status-pending"));
  assert.ok(!events.some((event) => event.event === "explanation" && event.data.status === "pending"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer.includes("status 事件里的 pending job")));
  assert.equal(events.filter((event) => event.event === "done").length, 1);
  assert.equal(events.at(-1).event, "done");
}

async function testChunkedPendingStatusSplitAcrossChunksPollsUntilCompleted() {
  const calls = [];
  const requests = [];
  const pendingStatus = {
    status: "pending",
    stream_stage: "chat_async_job",
    job_id: "job-chunked-split-status-pending",
    request_id: "req-chunked-split-status-pending",
    retry_after_ms: 1,
    retryable: true,
  };
  const chatStream = buildChatStreamModule(
    async (pathname, options = {}) => {
      calls.push({ pathname, options });
      if (pathname === operationPath("pollChatJob", { job_id: "job-chunked-split-status-pending" })) {
        return {
          statusCode: 200,
          data: {
            status: "completed",
            job_id: "job-chunked-split-status-pending",
            request_id: "req-chunked-split-status-pending",
            retry_after_ms: 500,
            response: {
              session_id: "s1",
              status: "completed",
              question_type: "concept",
              route: "qa",
              final_answer: "跨 chunk 的小程序 SSE pending status 会继续轮询后台任务。",
              explanation: {
                topic: "SSE chunk split",
                steps: ["event 与 data 分包时仍应保留事件名。"],
              },
            },
          },
          requestId: "req-chunked-split-status-pending",
          clientRequestId: "client-chunked-split-status-pending",
          callId: "call-chunked-split-status-pending",
        };
      }
      throw new Error(`unexpected call ${pathname}`);
    },
    {
      containerEnabled: false,
      taroRequest: chunkedRawSseRequest(
        [
          "event: status\n",
          `data: ${JSON.stringify(pendingStatus)}\n\n`,
          "event: done\n",
          `data: ${JSON.stringify({ message: "处理完成" })}\n\n`,
        ],
        requests,
      ),
    },
  );

  const events = await runChatStream(chatStream, {
    user_id: "u1",
    session_id: "s1",
    question: "详细解释 Java DDD",
    subject_id: "data-structure",
    allow_web: true,
  });

  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("pollChatJob", { job_id: "job-chunked-split-status-pending" }),
  ]);
  assert.equal(calls[0].options.method, "POST");
  assert.equal(calls[0].options.header["X-Request-ID"], "req-chunked-split-status-pending");
  assert.ok(events.some((event) => event.event === "status" && event.data.job_id === "job-chunked-split-status-pending"));
  assert.ok(!events.some((event) => event.event === "message" && event.data.job_id === "job-chunked-split-status-pending"));
  assert.ok(events.some((event) => event.event === "explanation" && event.data.final_answer.includes("跨 chunk 的小程序 SSE pending status")));
  assert.equal(events.filter((event) => event.event === "done").length, 1);
  assert.equal(events.at(-1).event, "done");
}

async function testSyncFallbackInlineFailureSurfacesError() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "failed",
          session_id: "s1",
          question_type: "realtime_or_fresh",
          route: "explain",
          final_answer: "后台任务失败",
          job_id: "job-inline-failed",
          request_id: "req-inline-failed",
          retry_after_ms: 75,
          retryable: true,
          streaming_degraded_reason: "workflow_error",
          degraded: true,
        },
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "今天 HTTP 最新版本是什么？",
      subject_id: "data-structure",
      allow_web: true,
    }),
    (error) => {
      assert.match(error.message, /后台任务失败/);
      assert.equal(error.reason, "workflow_error");
      assert.equal(error.retryable, true);
      assert.equal(error.jobId, "job-inline-failed");
      assert.equal(error.job_id, "job-inline-failed");
      assert.equal(error.requestId, "req-inline-failed");
      assert.equal(error.request_id, "req-inline-failed");
      assert.equal(error.retryAfterMs, 75);
      assert.equal(error.retry_after_ms, 75);
      return true;
    },
  );
  assert.deepEqual(calls.map((call) => call.pathname), [operationPath("chatSync")]);
}

async function testSyncFallbackHttpFailurePreservesMetadata() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 503,
        data: {
          error: "模型服务暂时不可用",
          reason: "model_unavailable",
          retryable: true,
          job_id: "job-sync-http-failed",
          request_id: "req-sync-http-failed",
          client_request_id: "client-sync-http-failed",
          call_id: "call-sync-http-failed",
        },
        requestId: "req-transport-fallback",
        clientRequestId: "client-transport-fallback",
        callId: "call-transport-fallback",
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "今天 HTTP 最新版本是什么？",
      subject_id: "data-structure",
      allow_web: true,
    }),
    (error) => {
      assert.match(error.message, /模型服务暂时不可用/);
      assert.equal(error.reason, "model_unavailable");
      assert.equal(error.retryable, true);
      assert.equal(error.statusCode, 503);
      assert.equal(error.status_code, 503);
      assert.equal(error.jobId, "job-sync-http-failed");
      assert.equal(error.requestId, "req-sync-http-failed");
      assert.equal(error.clientRequestId, "client-sync-http-failed");
      assert.equal(error.callId, "call-sync-http-failed");
      return true;
    },
  );
  assert.deepEqual(calls.map((call) => call.pathname), [operationPath("chatSync")]);
}

async function testSyncFallbackRejectsNonContractSuccessStatus() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 201,
        data: {
          status: "completed",
          session_id: "s1",
          question_type: "concept",
          route: "qa",
          final_answer: "非契约成功码不应被接受。",
        },
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "今天 HTTP 最新版本是什么？",
      subject_id: "data-structure",
      allow_web: true,
    }),
    (error) => {
      assert.match(error.message, /Unexpected response status 201 .* expected 200/);
      assert.equal(error.reason, "chat_sync_status_contract_violation");
      assert.equal(error.retryable, false);
      assert.equal(error.statusCode, 201);
      assert.equal(error.status_code, 201);
      return true;
    },
  );
  assert.deepEqual(calls.map((call) => call.pathname), [operationPath("chatSync")]);
}

async function testPendingJobPollRejectsNonContractSuccessStatus() {
  const calls = [];
  const chatStream = buildChatStreamModule(async (pathname, options = {}) => {
    calls.push({ pathname, options });
    if (pathname === operationPath("chatSync")) {
      return {
        statusCode: 200,
        data: {
          status: "pending",
          job_id: "job-non-contract-status",
          request_id: "req-non-contract-status",
          retry_after_ms: 1,
        },
      };
    }
    if (pathname === operationPath("pollChatJob", { job_id: "job-non-contract-status" })) {
      return {
        statusCode: 201,
        data: {
          status: "completed",
          job_id: "job-non-contract-status",
          request_id: "req-non-contract-status",
          retry_after_ms: 500,
          response: { final_answer: "非契约成功码不应被接受。" },
        },
      };
    }
    throw new Error(`unexpected call ${pathname}`);
  });

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "详细解释 Java DDD",
      subject_id: "data-structure",
    }),
    (error) => {
      assert.match(error.message, /Unexpected response status 201 .* expected 200/);
      assert.equal(error.reason, "chat_job_http_status_contract_violation");
      assert.equal(error.retryable, false);
      assert.equal(error.statusCode, 201);
      assert.equal(error.jobId, "job-non-contract-status");
      return true;
    },
  );
  assert.deepEqual(calls.map((call) => call.pathname), [
    operationPath("chatSync"),
    operationPath("pollChatJob", { job_id: "job-non-contract-status" }),
  ]);
}

async function testChunkedSseErrorPreservesFailureMetadata() {
  const requests = [];
  const chatStream = buildChatStreamModule(
    async () => {
      throw new Error("sync fallback should not be called for chunked SSE");
    },
    {
      containerEnabled: false,
      taroRequest: chunkedSseRequest(
        [
          {
            event: "error",
            data: {
              status: "failed",
              error: "后台任务失败",
              reason: "workflow_error",
              retryable: true,
              job_id: "job-chunked-failed",
              request_id: "req-chunked-failed",
              client_request_id: "client-chunked-failed",
              call_id: "call-chunked-failed",
              retry_after_ms: 3000,
            },
          },
        ],
        requests,
      ),
    },
  );

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "今天 HTTP 最新版本是什么？",
      subject_id: "data-structure",
      allow_web: true,
    }),
    (error) => {
      assert.match(error.message, /后台任务失败/);
      assert.equal(error.reason, "workflow_error");
      assert.equal(error.retryable, true);
      assert.equal(error.jobId, "job-chunked-failed");
      assert.equal(error.job_id, "job-chunked-failed");
      assert.equal(error.requestId, "req-chunked-failed");
      assert.equal(error.request_id, "req-chunked-failed");
      assert.equal(error.clientRequestId, "client-chunked-failed");
      assert.equal(error.client_request_id, "client-chunked-failed");
      assert.equal(error.callId, "call-chunked-failed");
      assert.equal(error.call_id, "call-chunked-failed");
      assert.equal(error.retryAfterMs, 3000);
      assert.equal(error.retry_after_ms, 3000);
      return true;
    },
  );
  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
  assert.equal(requests[0].method, "POST");
  assert.equal(requests[0].url, apiUrl("streamChat"));
}

async function testChunkedHttpFailurePreservesMetadata() {
  const requests = [];
  const chatStream = buildChatStreamModule(
    async () => {
      throw new Error("sync fallback should not be called for chunked HTTP failure");
    },
    {
      containerEnabled: false,
      taroRequest: (options) => {
        requests.push(options);
        return {
          onChunkReceived() {},
          abort() {},
          then(onFulfilled, onRejected) {
            return Promise.resolve({
              statusCode: 503,
              data: {
                error: "模型服务暂时不可用",
                reason: "model_unavailable",
                retryable: true,
                job_id: "job-chunked-http-failed",
                request_id: "req-chunked-http-failed",
                client_request_id: "client-chunked-http-failed",
                call_id: "call-chunked-http-failed",
              },
            }).then(onFulfilled, onRejected);
          },
        };
      },
    },
  );

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "今天 HTTP 最新版本是什么？",
      subject_id: "data-structure",
      allow_web: true,
    }),
    (error) => {
      assert.match(error.message, /聊天请求失败/);
      assert.equal(error.reason, "model_unavailable");
      assert.equal(error.retryable, true);
      assert.equal(error.statusCode, 503);
      assert.equal(error.status_code, 503);
      assert.equal(error.jobId, "job-chunked-http-failed");
      assert.equal(error.requestId, "req-chunked-http-failed");
      assert.equal(error.clientRequestId, "client-chunked-http-failed");
      assert.equal(error.callId, "call-chunked-http-failed");
      return true;
    },
  );
  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
}

async function testChunkedRejectsNonContractSuccessStatus() {
  const requests = [];
  const chatStream = buildChatStreamModule(
    async () => {
      throw new Error("sync fallback should not be called for chunked non-contract status");
    },
    {
      containerEnabled: false,
      taroRequest: chunkedSseRequest([], requests, 201),
    },
  );

  await assert.rejects(
    () => runChatStream(chatStream, {
      user_id: "u1",
      session_id: "s1",
      question: "今天 HTTP 最新版本是什么？",
      subject_id: "data-structure",
      allow_web: true,
    }),
    (error) => {
      assert.match(error.message, /Unexpected response status 201 .* expected 200/);
      assert.equal(error.reason, "chat_stream_status_contract_violation");
      assert.equal(error.retryable, false);
      assert.equal(error.statusCode, 201);
      return true;
    },
  );
  assert.equal(requests.length, 1);
  assert.equal(requests[0].enableChunked, true);
}

(async () => {
  await testPendingJobPollsUntilCompleted();
  await testPendingJobPollFallsBackToGetWhenPostPollUnavailable();
  await testPendingJobPollFailureSurfacesJobError();
  await testPendingJobPollExpiredSurfacesServerExpiration();
  await testPendingJobPollTransportErrorRetriesWithContractPath();
  await testChunkedCompletedStreamUsesDirectSseWithoutSyncFallback();
  await testChunkedPendingJobPollsUntilCompleted();
  await testChunkedPendingStatusEventPollsUntilCompleted();
  await testChunkedPendingStatusSplitAcrossChunksPollsUntilCompleted();
  await testSyncFallbackInlineFailureSurfacesError();
  await testSyncFallbackHttpFailurePreservesMetadata();
  await testSyncFallbackRejectsNonContractSuccessStatus();
  await testPendingJobPollRejectsNonContractSuccessStatus();
  await testChunkedSseErrorPreservesFailureMetadata();
  await testChunkedHttpFailurePreservesMetadata();
  await testChunkedRejectsNonContractSuccessStatus();
  console.log("chat-stream integration tests passed");
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
