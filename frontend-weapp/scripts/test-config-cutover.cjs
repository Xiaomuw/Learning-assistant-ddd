const assert = require("node:assert/strict");
const path = require("node:path");

const root = path.resolve(__dirname, "..");
const configPath = path.join(root, "config/index.js");
const ENV_KEYS = [
  "TARO_APP_API_BASE",
  "TARO_APP_API_TRANSPORT",
  "TARO_APP_CLOUD_ENV",
  "TARO_APP_CONTAINER_SERVICE",
  "TARO_APP_CHAT_DEBUG_PROCESS",
  "TARO_APP_ID",
  "WECHAT_MINI_APP_ID",
];

function withEnv(env, callback) {
  const previous = new Map(ENV_KEYS.map((key) => [key, process.env[key]]));
  try {
    for (const key of ENV_KEYS) {
      if (Object.prototype.hasOwnProperty.call(env, key)) {
        process.env[key] = env[key];
      } else {
        delete process.env[key];
      }
    }
    delete require.cache[require.resolve(configPath)];
    return callback(require(configPath)());
  } finally {
    delete require.cache[require.resolve(configPath)];
    for (const [key, value] of previous.entries()) {
      if (value === undefined) {
        delete process.env[key];
      } else {
        process.env[key] = value;
      }
    }
  }
}

function defineValue(config, key) {
  const raw = config.defineConstants[`process.env.${key}`];
  assert.equal(typeof raw, "string", `${key} should be defined`);
  return JSON.parse(raw);
}

function assertBaseConfig(config) {
  assert.equal(config.projectName, "learning-assistant-weapp");
  assert.equal(config.sourceRoot, "src");
  assert.equal(config.outputRoot, "dist");
  assert.equal(config.mini.webpackChain instanceof Function, true);
}

function testDefaultRequestBuildKeepsFastApiRollbackBase() {
  withEnv({}, (config) => {
    assertBaseConfig(config);
    assert.equal(defineValue(config, "TARO_APP_API_TRANSPORT"), "request");
    assert.equal(defineValue(config, "TARO_APP_API_BASE"), "http://127.0.0.1:8000/api");
    assert.equal(defineValue(config, "TARO_APP_CLOUD_ENV"), "");
    assert.equal(defineValue(config, "TARO_APP_CONTAINER_SERVICE"), "");
    assert.equal(defineValue(config, "TARO_APP_CHAT_DEBUG_PROCESS"), "false");
    assert.equal(defineValue(config, "TARO_APP_ID"), "touristappid");
  });
}

function testJavaGatewayBuildInjectsDirectGatewayBase() {
  withEnv(
    {
      TARO_APP_API_BASE: "http://127.0.0.1:8100/api",
      TARO_APP_ID: "wx-java-cutover",
    },
    (config) => {
      assertBaseConfig(config);
      assert.equal(defineValue(config, "TARO_APP_API_TRANSPORT"), "request");
      assert.equal(defineValue(config, "TARO_APP_API_BASE"), "http://127.0.0.1:8100/api");
      assert.equal(defineValue(config, "TARO_APP_ID"), "wx-java-cutover");
    }
  );
}

function testCloudContainerBuildInjectsContainerTransport() {
  withEnv(
    {
      TARO_APP_API_TRANSPORT: "container",
      TARO_APP_CLOUD_ENV: "prod-cloud-1",
      TARO_APP_CONTAINER_SERVICE: "learning-gateway",
      WECHAT_MINI_APP_ID: "wx-from-secret",
    },
    (config) => {
      assertBaseConfig(config);
      assert.equal(defineValue(config, "TARO_APP_API_TRANSPORT"), "container");
      assert.equal(defineValue(config, "TARO_APP_API_BASE"), "");
      assert.equal(defineValue(config, "TARO_APP_CLOUD_ENV"), "prod-cloud-1");
      assert.equal(defineValue(config, "TARO_APP_CONTAINER_SERVICE"), "learning-gateway");
      assert.equal(defineValue(config, "TARO_APP_ID"), "wx-from-secret");
    }
  );
}

function testExplicitApiBaseWinsEvenForContainerBuild() {
  withEnv(
    {
      TARO_APP_API_TRANSPORT: "container",
      TARO_APP_API_BASE: "https://gateway.example.com/api",
      TARO_APP_CLOUD_ENV: "prod-cloud-1",
      TARO_APP_CONTAINER_SERVICE: "learning-gateway",
    },
    (config) => {
      assertBaseConfig(config);
      assert.equal(defineValue(config, "TARO_APP_API_TRANSPORT"), "container");
      assert.equal(defineValue(config, "TARO_APP_API_BASE"), "https://gateway.example.com/api");
      assert.equal(defineValue(config, "TARO_APP_CLOUD_ENV"), "prod-cloud-1");
      assert.equal(defineValue(config, "TARO_APP_CONTAINER_SERVICE"), "learning-gateway");
    }
  );
}

testDefaultRequestBuildKeepsFastApiRollbackBase();
testJavaGatewayBuildInjectsDirectGatewayBase();
testCloudContainerBuildInjectsContainerTransport();
testExplicitApiBaseWinsEvenForContainerBuild();
console.log("Taro config cutover tests passed");
