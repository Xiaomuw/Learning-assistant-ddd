const assert = require("node:assert/strict");
const fs = require("node:fs");
const Module = require("node:module");
const path = require("node:path");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");

function toArrayBuffer(bytes) {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
}

function buildCoreModule() {
  const source = fs.readFileSync(path.join(root, "src/services/chat-stream-core.ts"), "utf8");
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2020
    }
  });
  const filename = path.join(root, "src/services/chat-stream-core.test.cjs");
  const mod = new Module(filename, module);
  mod.filename = filename;
  mod.paths = Module._nodeModulePaths(path.dirname(filename));
  mod._compile(compiled.outputText, filename);
  return mod.exports;
}

const {
  boundedChatJobRetryAfterMs,
  buildDisplayAnswerContent,
  buildChatStreamPayload,
  chatJobPollDecision,
  createSSEParser,
  dedupeDisplayAnswer,
  decodeUtf8,
  recordStreamChunkDiagnostics,
  recordStreamEventDiagnostics
} = buildCoreModule();

{
  {
    assert.deepEqual(
      buildChatStreamPayload({
        user_id: "u1",
        session_id: "s1",
        question: "HTTP/3 是什么？",
        subject_id: "computer-network"
      }),
      {
        user_id: "u1",
        session_id: "s1",
        question: "HTTP/3 是什么？",
        subject_id: "computer-network",
        thinking_mode: false,
        allow_web: false
      }
    );
    assert.equal(
      buildChatStreamPayload({
        user_id: "u1",
        session_id: "s1",
        question: "联网搜索 HTTP/3 现状",
        subject_id: "computer-network",
        allow_web: true,
        client_request_id: " client-1 "
      }).client_request_id,
      "client-1"
    );
    const sharedPayload = buildChatStreamPayload({
      user_id: "u1",
      session_id: "s1",
      question: "今天有什么新标准？",
      subject_id: "computer-network",
      thinking_mode: false,
      allow_web: true
    });
    assert.deepEqual(sharedPayload, {
      user_id: "u1",
      session_id: "s1",
      question: "今天有什么新标准？",
      subject_id: "computer-network",
      thinking_mode: false,
      allow_web: true
    });
    const chatStreamSource = fs.readFileSync(path.join(root, "src/services/chat-stream.ts"), "utf8");
    assert.equal(
      (chatStreamSource.match(/buildPublicApiRequest\("chatSync", \{ body: requestPayload \}\)/g) || []).length,
      1,
      "sync fallback should build its request from generated chatSync metadata"
    );
    assert.equal(
      (chatStreamSource.match(/buildPublicApiRequest\("streamChat", \{ body: requestPayload \}\)/g) || []).length,
      1,
      "chunked transport should build its request from generated streamChat metadata"
    );
    assert.equal(
      (chatStreamSource.match(/data: syncRequest\.body|data: streamRequest\.body/g) || []).length,
      2,
      "chunked and sync fallback transports should both send generated request bodies"
    );
    assert.equal(
      (chatStreamSource.match(/data: payload/g) || []).length,
      0,
      "chat transports should not bypass the normalized payload"
    );
  }

  {
    const messages = [];
    const parser = createSSEParser((message) => messages.push(message));
    parser.push('event: answer_delta\ndata: {"delta":"HT');
    parser.push('TP","streaming_mode":"token","is_synthetic_delta":false}\n\n');

    assert.equal(messages.length, 1);
    assert.equal(messages[0].event, "answer_delta");
    assert.deepEqual(JSON.parse(messages[0].data), {
      delta: "HTTP",
      streaming_mode: "token",
      is_synthetic_delta: false
    });
  }

  {
    const messages = [];
    const parser = createSSEParser((message) => messages.push(message));
    parser.push('event: answer_delta\r\ndata: {"delta":"A"}\r\n\r\nevent: done\ndata: {"message":"ok"}\n\n');

    assert.equal(messages.length, 2);
    assert.equal(messages[0].event, "answer_delta");
    assert.equal(messages[1].event, "done");
    assert.deepEqual(JSON.parse(messages[1].data), { message: "ok" });
  }

  {
    const messages = [];
    const parser = createSSEParser((message) => messages.push(message));
    const encoder = new TextEncoder();
    const decoder = new TextDecoder("utf-8");
    const raw = 'event: answer_delta\ndata: {"delta":"你好","streaming_mode":"token","is_synthetic_delta":false}\n\n';
    const encoded = encoder.encode(raw);
    const firstChineseByte = encoded.findIndex((byte) => byte === 0xe4);
    assert.ok(firstChineseByte > 0, "test fixture should contain a Chinese UTF-8 sequence");

    parser.push(decodeUtf8(toArrayBuffer(encoded.slice(0, firstChineseByte + 1)), decoder));
    parser.push(decodeUtf8(toArrayBuffer(encoded.slice(firstChineseByte + 1)), decoder));

    assert.equal(messages.length, 1);
    assert.deepEqual(JSON.parse(messages[0].data), {
      delta: "你好",
      streaming_mode: "token",
      is_synthetic_delta: false
    });
  }

  {
    assert.equal(
      buildDisplayAnswerContent(
        "HTTP 是 Web 中客户端和服务器之间通信的一套应用层规则。",
        {
          topic: "HTTP",
          steps: [
            "HTTP 的全称是 HyperText Transfer Protocol，中文叫超文本传输协议。",
            "它规定客户端如何请求资源、服务器如何返回资源。",
            "HTTP 采用请求-响应模型。"
          ]
        }
      ),
      [
        "HTTP 是 Web 中客户端和服务器之间通信的一套应用层规则。",
        "HTTP 的全称是 HyperText Transfer Protocol，中文叫超文本传输协议。",
        "它规定客户端如何请求资源、服务器如何返回资源。",
        "HTTP 采用请求-响应模型。"
      ].join("\n\n")
    );
    assert.equal(
      buildDisplayAnswerContent("", {
        topic: "HTTP",
        steps: ["HTTP 是应用层协议。", "它使用请求-响应模型。"]
      }),
      "HTTP 是应用层协议。\n\n它使用请求-响应模型。"
    );
    assert.equal(dedupeDisplayAnswer("1 + 1 = 2。 1 + 1 = 2。"), "1 + 1 = 2。");
    assert.equal(
      dedupeDisplayAnswer("HTTP 是 Web 中客户端和服务器之间通信的一套应用层规则。 HTTP 是 Web 中客户端和服务器之间通信的一套应用层规则。"),
      "HTTP 是 Web 中客户端和服务器之间通信的一套应用层规则。"
    );
    assert.equal(
      dedupeDisplayAnswer("第一段。\n\n第一段。\n\n第二段。"),
      "第一段。\n\n第二段。"
    );
  }

  {
    assert.equal(boundedChatJobRetryAfterMs(undefined), 2000);
    assert.equal(boundedChatJobRetryAfterMs(50), 1000);
    assert.equal(boundedChatJobRetryAfterMs(15000), 10000);
    assert.equal(boundedChatJobRetryAfterMs("3200"), 3200);

    assert.deepEqual(
      chatJobPollDecision({
        status: "completed",
        retry_after_ms: 500,
        response: { final_answer: "完成" }
      }),
      {
        status: "completed",
        retryAfterMs: 1000,
        response: { final_answer: "完成" }
      }
    );

    assert.deepEqual(
      chatJobPollDecision({
        status: "failed",
        retry_after_ms: 12000,
        error: { error: "后台任务失败", reason: "chat_job_failed" }
      }),
      {
        status: "failed",
        retryAfterMs: 10000,
        error: { error: "后台任务失败", reason: "chat_job_failed" }
      }
    );

    assert.deepEqual(
      chatJobPollDecision({ status: "pending", retry_after_ms: 2500 }),
      {
        status: "pending",
        retryAfterMs: 2500
      }
    );

    assert.deepEqual(
      chatJobPollDecision({
        status: "expired",
        job_id: "job-expired",
        request_id: "req-expired",
        retry_after_ms: 2500
      }),
      {
        status: "failed",
        retryAfterMs: 2500,
        error: {
          error: "Chat job returned non-contract status expired",
          reason: "chat_job_status_contract_violation",
          actual_status: "expired",
          job_id: "job-expired",
          request_id: "req-expired",
          retryable: false
        }
      }
    );
  }

  {
    const diagnostics = {
      transport: "chunked",
      chunkSupported: true,
      chunkCount: 0,
      parsedEventCount: 0,
      realTokenDeltaCount: 0,
      syntheticDeltaCount: 0
    };

    assert.deepEqual(recordStreamChunkDiagnostics(diagnostics, 12), { force: true });
    assert.equal(diagnostics.chunkCount, 1);
    assert.equal(diagnostics.firstChunkMs, 12);

    assert.deepEqual(recordStreamChunkDiagnostics(diagnostics, 20), { force: false });
    assert.equal(diagnostics.chunkCount, 2);
    assert.equal(diagnostics.firstChunkMs, 12);

    assert.deepEqual(
      recordStreamEventDiagnostics(
        diagnostics,
        "answer_delta",
        { delta: "HTTP", streaming_mode: "token", is_synthetic_delta: false },
        25
      ),
      { force: true }
    );
    assert.equal(diagnostics.parsedEventCount, 1);
    assert.equal(diagnostics.realTokenDeltaCount, 1);
    assert.equal(diagnostics.firstRealTokenDeltaMs, 25);

    assert.deepEqual(
      recordStreamEventDiagnostics(
        diagnostics,
        "answer_delta",
        { delta: " 是", streaming_mode: "token", is_synthetic_delta: false },
        30
      ),
      { force: false }
    );
    assert.equal(diagnostics.realTokenDeltaCount, 2);

    assert.deepEqual(
      recordStreamEventDiagnostics(
        diagnostics,
        "answer_delta",
        { delta: " 应用层协议", streaming_mode: "token", is_synthetic_delta: "false" },
        32
      ),
      { force: false }
    );
    assert.equal(diagnostics.realTokenDeltaCount, 3);
    assert.equal(diagnostics.syntheticDeltaCount, 0);

    assert.deepEqual(
      recordStreamEventDiagnostics(
        diagnostics,
        "answer_delta",
        { delta: "HTTP 是应用层协议。", streaming_mode: "node", is_synthetic_delta: true },
        35
      ),
      { force: true }
    );
    assert.equal(diagnostics.syntheticDeltaCount, 1);
    assert.equal(diagnostics.degradedReason, "node_synthetic_delta");
  }

  console.log("chat-stream core tests passed");
}
