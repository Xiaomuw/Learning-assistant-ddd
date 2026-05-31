const assert = require("node:assert/strict");
const path = require("node:path");
const { pathToFileURL } = require("node:url");

const root = path.resolve(__dirname, "..");
const configUrl = pathToFileURL(path.join(root, "next.config.mjs"));
let importCounter = 0;

async function loadConfig(env) {
  const previous = {
    INTERNAL_API_BASE: process.env.INTERNAL_API_BASE,
    NEXT_PUBLIC_API_BASE: process.env.NEXT_PUBLIC_API_BASE,
  };
  try {
    if ("INTERNAL_API_BASE" in env) {
      process.env.INTERNAL_API_BASE = env.INTERNAL_API_BASE;
    } else {
      delete process.env.INTERNAL_API_BASE;
    }
    if ("NEXT_PUBLIC_API_BASE" in env) {
      process.env.NEXT_PUBLIC_API_BASE = env.NEXT_PUBLIC_API_BASE;
    } else {
      delete process.env.NEXT_PUBLIC_API_BASE;
    }
    importCounter += 1;
    const module = await import(`${configUrl.href}?cutover_case=${importCounter}`);
    return module.default;
  } finally {
    if (previous.INTERNAL_API_BASE === undefined) {
      delete process.env.INTERNAL_API_BASE;
    } else {
      process.env.INTERNAL_API_BASE = previous.INTERNAL_API_BASE;
    }
    if (previous.NEXT_PUBLIC_API_BASE === undefined) {
      delete process.env.NEXT_PUBLIC_API_BASE;
    } else {
      process.env.NEXT_PUBLIC_API_BASE = previous.NEXT_PUBLIC_API_BASE;
    }
  }
}

async function rewriteDestination(env) {
  const config = await loadConfig(env);
  assert.equal(typeof config.rewrites, "function");
  const rewrites = await config.rewrites();
  assert.equal(Array.isArray(rewrites), true);
  assert.deepEqual(
    rewrites.map((rewrite) => rewrite.source),
    ["/api/:path*"]
  );
  return rewrites[0].destination;
}

async function testJavaInternalApiBaseDrivesApiRewrite() {
  const destination = await rewriteDestination({
    INTERNAL_API_BASE: "http://gateway-service:8100/api",
    NEXT_PUBLIC_API_BASE: "/api",
  });
  assert.equal(destination, "http://gateway-service:8100/api/:path*");
}

async function testTrailingSlashIsNormalized() {
  const destination = await rewriteDestination({
    INTERNAL_API_BASE: "http://gateway-service:8100/api/",
    NEXT_PUBLIC_API_BASE: "/api",
  });
  assert.equal(destination, "http://gateway-service:8100/api/:path*");
}

async function testRelativePublicApiBaseCannotSelfProxy() {
  const destination = await rewriteDestination({
    NEXT_PUBLIC_API_BASE: "/api",
  });
  assert.equal(destination, "http://127.0.0.1:8000/api/:path*");
}

async function testAbsolutePublicApiBaseIsAllowedWhenInternalMissing() {
  const destination = await rewriteDestination({
    NEXT_PUBLIC_API_BASE: "https://gateway.example.com/api",
  });
  assert.equal(destination, "https://gateway.example.com/api/:path*");
}

async function main() {
  await testJavaInternalApiBaseDrivesApiRewrite();
  await testTrailingSlashIsNormalized();
  await testRelativePublicApiBaseCannotSelfProxy();
  await testAbsolutePublicApiBaseIsAllowedWhenInternalMissing();
  console.log("H5 Next config cutover tests passed");
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
