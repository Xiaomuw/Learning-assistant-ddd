const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const ts = require("typescript");

const root = path.resolve(__dirname, "..");
const contractsRuntime = require(path.resolve(root, "../contracts/generated/typescript/runtime.js"));
const { buildPublicApiRequest, buildPublicServiceApiRequest } = contractsRuntime;

function compileRoute(fetchImpl, env = {}) {
  const source = fs.readFileSync(path.join(root, "app/api/chat/route.ts"), "utf8");
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2022,
    },
  });
  const module = { exports: {} };
  const sandbox = {
    Headers,
    ReadableStream,
    Response,
    console,
    fetch: fetchImpl,
    module,
    exports: module.exports,
    process: { env },
    require(specifier) {
      if (specifier === "next/server") {
        return {};
      }
      if (specifier.includes("contracts/generated/typescript/runtime")) {
        return contractsRuntime;
      }
      return require(specifier);
    },
    clearTimeout,
    setTimeout(callback) {
      return setImmediate(callback);
    },
  };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(compiled.outputText, sandbox, {
    filename: path.join(os.tmpdir(), "frontend-chat-proxy-route-test.cjs"),
  });
  return module.exports;
}

function request(body = "{}", headers = {}) {
  const normalized = new Map(
    Object.entries(headers).map(([key, value]) => [key.toLowerCase(), value])
  );
  return {
    async text() {
      return body;
    },
    headers: {
      get(name) {
        return normalized.get(name.toLowerCase()) ?? null;
      },
    },
    signal: undefined,
  };
}

function sseResponse(body = "event: done\ndata: {}\n\n", status = 200) {
  return new Response(body, {
    status,
    headers: { "content-type": "text/event-stream" },
  });
}

async function testUsesGeneratedStreamChatRequestForUpstreamProxy() {
  const calls = [];
  const route = compileRoute(
    async (url, init = {}) => {
      calls.push({ url, init });
      return sseResponse();
    },
    {
      INTERNAL_API_BASE: "http://gateway-service:8100/api",
      NEXT_PUBLIC_API_BASE: "/api",
    }
  );

  const response = await route.POST(
    request(JSON.stringify({ question: "HTTP 是什么？" }), {
      "content-type": "application/json; charset=utf-8",
      cookie: "la_access_token=token",
      authorization: "Bearer refresh-token",
      "x-client-request-id": "client-proxy-1",
      "x-request-id": "request-proxy-1",
      "x-source-policy": "notebook_only",
      "x-authenticated-user-id": "spoofed-user",
    })
  );

  const streamChat = buildPublicApiRequest("streamChat");
  const streamChatService = buildPublicServiceApiRequest("streamChat");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, `http://gateway-service:8100${streamChatService.path}`);
  assert.equal(calls[0].init.method, streamChat.method);
  assert.equal(calls[0].init.headers.accept, "text/event-stream");
  assert.equal(calls[0].init.headers["content-type"], "application/json; charset=utf-8");
  assert.equal(calls[0].init.headers.cookie, "la_access_token=token");
  assert.equal(calls[0].init.headers.authorization, "Bearer refresh-token");
  assert.equal(calls[0].init.headers["x-client-request-id"], "client-proxy-1");
  assert.equal(calls[0].init.headers["x-request-id"], "request-proxy-1");
  assert.equal(calls[0].init.headers["x-source-policy"], "notebook_only");
  assert.equal(calls[0].init.headers["x-authenticated-user-id"], undefined);
  assert.equal(response.status, 200);
  assert.match(response.headers.get("content-type") ?? "", /text\/event-stream/);
}

async function testRelativePublicApiBaseCannotBecomeProxyUpstream() {
  const calls = [];
  const route = compileRoute(
    async (url, init = {}) => {
      calls.push({ url, init });
      return sseResponse();
    },
    {
      NEXT_PUBLIC_API_BASE: "/api",
    }
  );

  await route.POST(request());

  const streamChat = buildPublicApiRequest("streamChat");
  const streamChatService = buildPublicServiceApiRequest("streamChat");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, `http://127.0.0.1:8000${streamChatService.path}`);
  assert.equal(calls[0].init.method, streamChat.method);
}

async function testRetryableUpstreamStatusUsesSameGeneratedRequest() {
  const calls = [];
  const route = compileRoute(
    async (url, init = {}) => {
      calls.push({ url, init });
      if (calls.length === 1) {
        return new Response("retry", { status: 503 });
      }
      return sseResponse();
    },
    {
      INTERNAL_API_BASE: "http://gateway-service:8100/api",
    }
  );

  const response = await route.POST(request());

  const streamChat = buildPublicApiRequest("streamChat");
  const streamChatService = buildPublicServiceApiRequest("streamChat");
  assert.equal(response.status, 200);
  assert.equal(calls.length, 2);
  for (const call of calls) {
    assert.equal(call.url, `http://gateway-service:8100${streamChatService.path}`);
    assert.equal(call.init.method, streamChat.method);
  }
}

async function main() {
  await testUsesGeneratedStreamChatRequestForUpstreamProxy();
  await testRelativePublicApiBaseCannotBecomeProxyUpstream();
  await testRetryableUpstreamStatusUsesSameGeneratedRequest();
  console.log("H5 chat proxy route tests passed");
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
