const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");

function compileTsModule(relativePath) {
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
    module,
    exports: module.exports,
    require,
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), `weapp-${path.basename(relativePath)}-metadata-test.cjs`),
  });
  return module.exports;
}

function testCamelCaseErrorMetadata() {
  const { normalizeChatErrorMetadata } = compileTsModule("src/services/chat-error-metadata.ts");
  const error = Object.assign(new Error("后台任务失败"), {
    reason: "workflow_error",
    retryable: false,
    jobId: "job-inline-failed-123456",
    requestId: "req-inline-failed-123456",
    retryAfterMs: 75,
  });

  const presentation = normalizeChatErrorMetadata(error);

  assert.equal(presentation.message, "后台任务失败");
  assert.equal(presentation.stage.status, "failed");
  assert.equal(presentation.stage.label, "处理失败");
  assert.match(presentation.stage.detail, /reason=workflow_error/);
  assert.match(presentation.stage.detail, /retry=75ms/);
  assert.match(presentation.stage.detail, /job=job-inline-/);
  assert.equal(presentation.diagnostics.degradedReason, "workflow_error");
  assert.equal(presentation.diagnostics.requestId, "req-inline-failed-123456");
  assert.equal(presentation.diagnostics.retryAfterMs, 75);
  assert.equal(presentation.messageMeta.errorReason, "workflow_error");
  assert.equal(presentation.messageMeta.retryable, false);
  assert.equal(presentation.messageMeta.jobId, "job-inline-failed-123456");
  assert.equal(presentation.messageMeta.requestId, "req-inline-failed-123456");
  assert.equal(presentation.messageMeta.retryAfterMs, 75);
}

function testSnakeCaseErrorMetadata() {
  const { normalizeChatErrorMetadata } = compileTsModule("src/services/chat-error-metadata.ts");
  const presentation = normalizeChatErrorMetadata({
    error: "模型响应超时",
    reason: "timeout",
    retryable: "false",
    job_id: "job-timeout-abcdef",
    request_id: "req-timeout-abcdef",
    client_request_id: "client-timeout-abcdef",
    call_id: "call-timeout-abcdef",
    retry_after_ms: 2500,
  });

  assert.equal(presentation.message, "模型响应超时");
  assert.equal(presentation.stage.label, "响应超时");
  assert.match(presentation.stage.detail, /不可自动重试/);
  assert.equal(presentation.messageMeta.retryable, false);
  assert.equal(presentation.diagnostics.clientRequestId, "client-timeout-abcdef");
  assert.equal(presentation.diagnostics.callId, "call-timeout-abcdef");
  assert.equal(presentation.diagnostics.retryAfterMs, 2500);
  assert.equal(presentation.messageMeta.jobId, "job-timeout-abcdef");
  assert.equal(presentation.messageMeta.requestId, "req-timeout-abcdef");
  assert.equal(presentation.messageMeta.retryAfterMs, 2500);
}

function testExpiredJobMetadata() {
  const { normalizeChatErrorMetadata } = compileTsModule("src/services/chat-error-metadata.ts");
  const presentation = normalizeChatErrorMetadata({
    error: "后台聊天任务已过期，请重新发送问题。",
    code: "chat_job_expired",
    retryable: false,
    job_id: "job-expired-abcdef",
    request_id: "req-expired-abcdef",
    retry_after_ms: 1000,
  });

  assert.equal(presentation.message, "后台聊天任务已过期，请重新发送问题。");
  assert.equal(presentation.stage.label, "任务已过期");
  assert.match(presentation.stage.detail, /reason=chat_job_expired/);
  assert.match(presentation.stage.detail, /不可自动重试/);
  assert.equal(presentation.messageMeta.errorReason, "chat_job_expired");
  assert.equal(presentation.messageMeta.retryable, false);
  assert.equal(presentation.messageMeta.jobId, "job-expired-abcdef");
  assert.equal(presentation.messageMeta.requestId, "req-expired-abcdef");
  assert.equal(presentation.messageMeta.retryAfterMs, 1000);
}

function testPlainErrorHasStableFallbacks() {
  const { normalizeChatErrorMetadata } = compileTsModule("src/services/chat-error-metadata.ts");
  const presentation = normalizeChatErrorMetadata(new Error("聊天连接中断"));

  assert.equal(presentation.message, "聊天连接中断");
  assert.equal(presentation.stage.status, "failed");
  assert.equal(presentation.diagnostics.degradedReason, "chat_stream_error");
  assert.equal(presentation.messageMeta.errorReason, "chat_stream_error");
  assert.equal(presentation.messageMeta.retryable, undefined);
  assert.equal(presentation.messageMeta.jobId, undefined);
  assert.equal(presentation.messageMeta.requestId, undefined);
  assert.equal(presentation.messageMeta.retryAfterMs, undefined);
}

testCamelCaseErrorMetadata();
testSnakeCaseErrorMetadata();
testExpiredJobMetadata();
testPlainErrorHasStableFallbacks();
console.log("chat error metadata tests passed");
