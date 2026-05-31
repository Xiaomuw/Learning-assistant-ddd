const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const root = path.resolve(__dirname, "..");
const projectRoot = path.resolve(root, "..");

function read(relativePath) {
  return fs.readFileSync(path.join(root, relativePath), "utf8");
}

function readProject(relativePath) {
  return fs.readFileSync(path.join(projectRoot, relativePath), "utf8");
}

function sourceFiles(relativePath, ignoredPrefixes = []) {
  const start = path.join(root, relativePath);
  const results = [];

  function walk(current) {
    if (!fs.existsSync(current)) return;
    const stat = fs.statSync(current);
    const relative = path.relative(root, current).replaceAll(path.sep, "/");
    if (ignoredPrefixes.some((prefix) => relative === prefix || relative.startsWith(`${prefix}/`))) {
      return;
    }
    if (stat.isDirectory()) {
      for (const child of fs.readdirSync(current)) {
        walk(path.join(current, child));
      }
      return;
    }
    if (/\.(tsx?|jsx?|cjs|mjs)$/.test(current)) {
      results.push(relative);
    }
  }

  walk(start);
  return results.sort();
}

function adminContractPaths() {
  const text = readProject("contracts/admin-api.openapi.yaml");
  return new Set([...text.matchAll(/^  (\/admin\/[^:]+):$/gm)].map((match) => match[1]));
}

function normalizeFrontendAdminPath(template) {
  return template
    .replace(/^[`"]|[`"]$/g, "")
    .split("?")[0]
    .replace(/\$\{encodeURIComponent\(userId\)\}/g, "{user_id}")
    .replace(/\$\{encodeURIComponent\(jobId\)\}/g, "{job_id}")
    .replace(/\$\{encodeURIComponent\(graphRunId\)\}/g, "{graph_run_id}")
    .replace(/\$\{encodeURIComponent\(questionId\)\}/g, "{question_id}")
    .replace(/\$\{encodeURIComponent\(subjectId\)\}/g, "{subject_id}");
}

function frontendAdminPaths() {
  const api = read("lib/api.ts");
  return new Set(
    [...api.matchAll(/[`"]\/admin\/[^`"]+[`"]/g)]
      .map((match) => normalizeFrontendAdminPath(match[0]))
      .filter((item) => item.startsWith("/admin/"))
  );
}

function testAdminRouteIsProtected() {
  const middleware = read("middleware.ts");
  const authProvider = read("components/AuthProvider.tsx");

  assert.match(middleware, /PROTECTED_PREFIXES = \[[^\]]*"\/admin"/s);
  assert.match(middleware, /"\/admin\/:path\*"/);
  assert.match(authProvider, /PROTECTED_PREFIXES = \[[^\]]*"\/admin"/s);
}

function testAdminApiClientStaysOutOfPublicContract() {
  const api = read("lib/api.ts");

  assert.match(api, /request<AdminMeResponse>\("\/admin\/me"\)/);
  assert.match(api, /request<AdminDashboardResponse>\("\/admin\/dashboard"\)/);
  assert.match(api, /request<AdminAuditLogListResponse>\(`\/admin\/audit-logs\?\$\{params\.toString\(\)\}`\)/);
  assert.match(api, /request<AdminUserListResponse>\(`\/admin\/users\?\$\{params\.toString\(\)\}`\)/);
  assert.match(api, /request<AdminUserDetailResponse>\(`\/admin\/users\/\$\{encodeURIComponent\(userId\)\}`\)/);
  assert.match(api, /request<AdminNotebookStatusListResponse>\("\/admin\/notebooks"\)/);
  assert.match(api, /request<AdminChatAsyncJobListResponse>\(`\/admin\/chat-async-jobs\?\$\{params\.toString\(\)\}`\)/);
  assert.match(api, /request<AdminChatAsyncJobDetailResponse>\(`\/admin\/chat-async-jobs\/\$\{encodeURIComponent\(jobId\)\}`\)/);
  assert.match(api, /request<AdminGraphRunListResponse>\(`\/admin\/graph-runs\?\$\{params\.toString\(\)\}`\)/);
  assert.match(api, /request<AdminGraphRunDetailResponse>\(`\/admin\/graph-runs\/\$\{encodeURIComponent\(graphRunId\)\}`\)/);
  assert.match(api, /request<AdminNodeRunListResponse>\(\s*`\/admin\/graph-runs\/\$\{encodeURIComponent\(graphRunId\)\}\/node-runs\?\$\{params\.toString\(\)\}`/s);
  assert.match(api, /request<AdminToolRunListResponse>\(\s*`\/admin\/graph-runs\/\$\{encodeURIComponent\(graphRunId\)\}\/tool-runs\?\$\{params\.toString\(\)\}`/s);
  assert.match(api, /request<AdminModelHealthResponse>\("\/admin\/system\/model\/health"\)/);
  assert.match(api, /request<AdminLangSmithHealthResponse>\("\/admin\/system\/langsmith\/health"\)/);
  assert.match(api, /request<AdminUserDetailResponse>\(`\/admin\/users\/\$\{encodeURIComponent\(userId\)\}\/status`/);
  assert.match(api, /request<AdminUserRefreshTokenRevokeResponse>\(\s*`\/admin\/users\/\$\{encodeURIComponent\(userId\)\}\/refresh-tokens\/revoke`/s);
  assert.match(api, /request<AdminChatAsyncJobRetryResponse>\(\s*`\/admin\/chat-async-jobs\/\$\{encodeURIComponent\(jobId\)\}\/retry`/s);
  assert.match(api, /request<AdminNotebookRebuildResponse>\(\s*`\/admin\/notebooks\/\$\{encodeURIComponent\(subjectId\)\}\/knowledge\/rebuild`/s);
  assert.match(api, /request<AdminMasteryReevaluationResponse>\(\s*`\/admin\/users\/\$\{encodeURIComponent\(userId\)\}\/mastery\/re-evaluate`/s);
  assert.match(api, /request<AdminQuestionImportResponse>\("\/admin\/questions\/import"/);
  assert.match(api, /request<AdminQuestionRetireResponse>\(\s*`\/admin\/questions\/\$\{encodeURIComponent\(questionId\)\}\/retire`/s);
  assert.doesNotMatch(api, /publicApiClient\.request\("admin/);
}

function testAdminApiTypesStayHandWrittenOutsideGeneratedPublicContract() {
  const api = read("lib/api.ts");
  const generatedImportBlocks = [
    ...api.matchAll(/import(?:\s+type)?\s+\{[\s\S]*?\}\s+from "\.\.\/\.\.\/contracts\/generated\/typescript\/[^"]+";/g),
  ];

  for (const importBlock of generatedImportBlocks) {
    assert.doesNotMatch(importBlock[0], /\bAdmin[A-Za-z0-9_]*\b/);
  }

  assert.match(api, /export interface AdminMeResponse/);
  assert.match(api, /export interface AdminDashboardResponse/);
  assert.match(api, /export type AdminUserAccountStatus = "active" \| "disabled"/);
  assert.doesNotMatch(api, /buildPublicApiRequest\([^)]*admin/i);
  assert.doesNotMatch(api, /buildPublicApiPath\([^)]*admin/i);
  assert.doesNotMatch(api, /createPublicApiClient\([^)]*admin/i);
}

function testAdminApiResponseTypesAvoidLooseDynamicShapes() {
  const api = read("lib/api.ts");
  const adminInterfaceBlocks = [...api.matchAll(/export interface (Admin[A-Za-z0-9_]*)[^{]*\{[\s\S]*?\n\}/g)];

  assert.ok(adminInterfaceBlocks.length >= 20);

  for (const match of adminInterfaceBlocks) {
    const interfaceName = match[1];
    const block = match[0];
    assert.doesNotMatch(block, /\[[^\]]+\]\s*:/, `${interfaceName} must not use index signatures`);
    assert.doesNotMatch(block, /\bany\b/, `${interfaceName} must not use any`);

    const unknownRecords = [...block.matchAll(/Record<string, unknown>/g)];
    if (interfaceName === "AdminAuditLogRecord") {
      assert.equal(unknownRecords.length, 1, "Only audit log payload may use Record<string, unknown>");
      assert.match(block, /payload: Record<string, unknown>;/);
    } else {
      assert.equal(unknownRecords.length, 0, `${interfaceName} must not use loose unknown records`);
    }
  }

  assert.match(api, /export interface AdminModelHealthResponse \{[\s\S]*?chat_model: string;[\s\S]*?supports_structured_output: boolean;[\s\S]*?\}/);
  assert.match(api, /export interface AdminLangSmithHealthResponse \{[\s\S]*?enabled: boolean;[\s\S]*?has_api_key: boolean;[\s\S]*?langchain_tracing_v2: boolean;[\s\S]*?\}/);
  assert.match(api, /export interface AdminNotebookKnowledgeStatus \{[\s\S]*?name\?: string;[\s\S]*?embedding_model_error\?: string;[\s\S]*?retrieval_ready\?: boolean;[\s\S]*?\}/);
  assert.match(api, /export interface AdminGraphRunListItem \{[\s\S]*?id: string;[\s\S]*?status: string;[\s\S]*?\}/);
  assert.match(api, /export interface AdminUserRefreshTokenRevokeResponse \{[\s\S]*?revoked_token_count: number;[\s\S]*?\}/);
  assert.match(api, /export interface AdminChatAsyncJobRetryResponse \{[\s\S]*?retry_request_id: string;[\s\S]*?\}/);
  const notebookStatusBlock = adminInterfaceBlocks.find((match) => match[1] === "AdminNotebookKnowledgeStatus")?.[0] ?? "";
  const graphRunBlock = adminInterfaceBlocks.find((match) => match[1] === "AdminGraphRunListItem")?.[0] ?? "";
  assert.doesNotMatch(api, /available_models\?: Array<Record<string, unknown>>/);
  assert.doesNotMatch(api, /revoked_count: number/);
  assert.doesNotMatch(api, /tracing_enabled\?: boolean/);
  assert.doesNotMatch(graphRunBlock, /graph_run_id\?: string/);
  assert.doesNotMatch(notebookStatusBlock, /subject_name\?: string/);
  assert.doesNotMatch(notebookStatusBlock, /chunk_count\?: number/);
  assert.doesNotMatch(notebookStatusBlock, /total_chunks\?: number/);
  assert.doesNotMatch(api, /\bitems\?: Admin[A-Za-z0-9_]*\[\]/);
  assert.doesNotMatch(api, /\bruns\?: Admin[A-Za-z0-9_]*\[\]/);
}

function testAdminWriteApiClientUsesExplicitWriteMethods() {
  const api = read("lib/api.ts");
  const writeApiContracts = [
    ["updateAdminUserStatus", /method: "POST"[\s\S]{0,120}JSON\.stringify\(\{ status \}\)/],
    ["revokeAdminRefreshTokens", /refresh-tokens\/revoke`[\s\S]{0,90}method: "POST"/],
    ["retryAdminChatAsyncJob", /chat-async-jobs\/\$\{encodeURIComponent\(jobId\)\}\/retry`[\s\S]{0,90}method: "POST"/],
    ["rebuildAdminNotebookKnowledge", /knowledge\/rebuild`[\s\S]{0,140}method: "POST"[\s\S]{0,140}source: "builtin_seed"/],
    ["reEvaluateAdminMastery", /mastery\/re-evaluate`[\s\S]{0,140}method: "POST"[\s\S]{0,140}subject_id: subjectId \|\| null/],
    ["importAdminQuestions", /"\/admin\/questions\/import"[\s\S]{0,140}method: "POST"[\s\S]{0,180}items,/],
    ["retireAdminQuestion", /questions\/\$\{encodeURIComponent\(questionId\)\}\/retire`[\s\S]{0,90}method: "POST"/],
  ];

  for (const [functionName, expectedPattern] of writeApiContracts) {
    assert.match(api, expectedPattern, `${functionName} must use explicit POST semantics`);
  }

  for (const functionName of ["revokeAdminRefreshTokens", "retryAdminChatAsyncJob", "retireAdminQuestion"]) {
    const functionBlock = api.match(new RegExp(`export function ${functionName}\\([^)]*\\)[\\s\\S]*?\\n\\}`));
    assert.ok(functionBlock, `${functionName} must exist`);
    assert.doesNotMatch(functionBlock[0], /\bbody\s*:/, `${functionName} must not send a request body`);
  }
}

function testFrontendAdminPathsStayCoveredByPrivateContract() {
  const contractPaths = adminContractPaths();
  const frontendPaths = frontendAdminPaths();
  const missing = [...frontendPaths].filter((item) => !contractPaths.has(item)).sort();

  assert.deepEqual(missing, []);
  assert.ok(frontendPaths.size >= 10);
}

function testAdminPageUsesSafeAuditSummary() {
  const page = read("app/admin/page.tsx");

  assert.match(page, /fetchAdminMe/);
  assert.match(page, /fetchAdminDashboard/);
  assert.match(page, /fetchAdminAuditLogs/);
  assert.match(page, /fetchAdminUsers/);
  assert.match(page, /fetchAdminUserDetail/);
  assert.match(page, /fetchAdminNotebooks/);
  assert.match(page, /fetchAdminChatAsyncJobs/);
  assert.match(page, /fetchAdminChatAsyncJobDetail/);
  assert.match(page, /fetchAdminGraphRuns/);
  assert.match(page, /fetchAdminGraphRunDetail/);
  assert.match(page, /fetchAdminNodeRuns/);
  assert.match(page, /fetchAdminToolRuns/);
  assert.match(page, /fetchAdminModelHealth/);
  assert.match(page, /fetchAdminLangSmithHealth/);
  assert.match(page, /updateAdminUserStatus/);
  assert.match(page, /revokeAdminRefreshTokens/);
  assert.match(page, /retryAdminChatAsyncJob/);
  assert.match(page, /rebuildAdminNotebookKnowledge/);
  assert.match(page, /reEvaluateAdminMastery/);
  assert.match(page, /importAdminQuestions/);
  assert.match(page, /retireAdminQuestion/);
  assert.match(page, /loadUserDetail/);
  assert.match(page, /selectedUserDetail\.user\.email/);
  assert.match(page, /selectedUserDetail\.active_refresh_token_count/);
  assert.match(page, /selectedUserDetail\.chat_async_jobs\?\.total/);
  assert.match(page, /loadChatJobDetail/);
  assert.match(page, /keyListSummary\(selectedChatJobDetail\.request_payload_keys\)/);
  assert.match(page, /error message hidden by admin redaction policy/);
  assert.match(page, /loadGraphRunDetail/);
  assert.match(page, /keyListSummary\(selectedGraphRunDetail\.metadata_keys\)/);
  assert.match(page, /selectedNodeRuns\.map/);
  assert.match(page, /selectedToolRuns\.map/);
  assert.match(page, /enabledWritePermissions/);
  assert.match(page, /permission\.endsWith\(":write"\)/);
  assert.match(page, /写权限状态/);
  assert.match(page, /后端仍会在 `\/api\/admin\/\*` 上做权限校验/);
  assert.match(page, /window\.confirm/);
  assert.match(page, /canWrite\("user:write"\)/);
  assert.match(page, /canWrite\("knowledge_base:write"\)/);
  assert.match(page, /canWrite\("chat_job:write"\)/);
  assert.match(page, /canWrite\("mastery:write"\)/);
  assert.match(page, /canWrite\("question:write"\)/);
  assert.match(page, /JSON\.parse\(questionImportText\)/);
  assert.match(page, /payloadSummary\(log\.payload\)/);
  assert.match(page, /\[redacted_key\]/);
  assert.match(page, /tokens\.some\(\(token\)/);
  assert.match(page, /safeAdminErrorMessage\(err,/);
  assert.match(page, /错误详情已隐藏/);
  assert.match(page, /safeAdminNoticeMessage\(result, `\$\{label\}已完成`\)/);
  assert.match(page, /log\.actor_user_id/);
  assert.match(page, /<span>Actor<\/span>/);
  assert.doesNotMatch(page, /setError\(err instanceof Error \? err\.message/);
  assert.doesNotMatch(page, /setActionMessage\(typeof result === "string" \? result/);
  assert.doesNotMatch(page, /JSON\.stringify\(log\.payload/);
  assert.doesNotMatch(page, /JSON\.stringify\(selectedUserDetail/);
  assert.doesNotMatch(page, /JSON\.stringify\(selectedChatJobDetail/);
  assert.doesNotMatch(page, /selectedChatJobDetail\.job\.error_message/);
  assert.doesNotMatch(page, /JSON\.stringify\(selectedGraphRunDetail/);
  assert.doesNotMatch(page, /JSON\.stringify\(selectedNodeRuns/);
  assert.doesNotMatch(page, /JSON\.stringify\(selectedToolRuns/);
  assert.doesNotMatch(page, /notebook\.subject_name/);
  assert.doesNotMatch(page, /run\.graph_run_id/);
  assert.doesNotMatch(page, /\?\? [A-Za-z0-9_]+\.items/);
  assert.doesNotMatch(page, /\?\? [A-Za-z0-9_]+\.runs/);
}

function testAdminPageOnlyUsesCentralAdminApiClient() {
  const page = read("app/admin/page.tsx");
  const pageWithoutUserFacingCopy = page
    .replace(/`\/api\/admin\/\*`/g, "")
    .replace(/\/api\/admin\/\*/g, "");

  assert.doesNotMatch(page, /\bfetch\s*\(/);
  assert.doesNotMatch(page, /\bAPI_BASE\b/);
  assert.doesNotMatch(pageWithoutUserFacingCopy, /\/api\/admin\/[A-Za-z0-9_/-]+/);
  assert.match(page, /from "@\/lib\/api"/);
}

function testAdminGatedPublicMutationWrappersStayOutOfUserFacingUi() {
  const api = read("lib/api.ts");
  const deprecatedFunctions = [
    "createNotebook",
    "deleteNotebook",
    "updateNotebook",
    "generateNotebookKnowledgeBase",
    "updateModelConfig",
  ];
  const forbiddenReferences = [
    ...deprecatedFunctions,
    "createSubject",
    "deleteSubject",
    "updateSubject",
    "generateKnowledgeBase",
  ];

  for (const functionName of deprecatedFunctions) {
    assert.match(
      api,
      new RegExp(`/\\*\\*[\\s\\S]{0,180}@deprecated[\\s\\S]{0,220}\\*/\\s*export function ${functionName}\\b`),
      `${functionName} must be explicitly documented as admin-gated/deprecated`
    );
  }

  const userFacingFiles = [
    ...sourceFiles("app", ["app/admin", "app/api"]),
    ...sourceFiles("components"),
  ];
  assert.ok(userFacingFiles.length > 0);

  for (const relativePath of userFacingFiles) {
    const source = read(relativePath);
    for (const functionName of forbiddenReferences) {
      assert.doesNotMatch(
        source,
        new RegExp(`\\b${functionName}\\b`),
        `${relativePath} must not call admin-gated public mutation wrapper ${functionName}`
      );
    }
  }
}

function testAdminGatedPublicMutationsStayOutOfH5SmokeAndCutoverScripts() {
  const forbiddenRuntimePatterns = [
    /\bapi\.(createNotebook|deleteNotebook|updateNotebook|generateNotebookKnowledgeBase|updateModelConfig)\b/,
    /operationCall\("(createNotebook|deleteNotebook|updateNotebook|generateNotebookKnowledgeBase|updateModelSettings)"/,
    /buildPublic(?:Service)?ApiRequest\("(createNotebook|deleteNotebook|updateNotebook|generateNotebookKnowledgeBase|updateModelSettings)"/,
  ];

  for (const relativePath of sourceFiles("scripts")) {
    const source = read(relativePath);
    for (const pattern of forbiddenRuntimePatterns) {
      assert.doesNotMatch(
        source,
        pattern,
        `${relativePath} must not treat admin-gated public mutations as ordinary H5 smoke/cutover calls`
      );
    }
  }
}

function testAdminWriteActionsArePermissionScoped() {
  const page = read("app/admin/page.tsx");

  assert.match(page, /canWrite\("user:write"\)[\s\S]{0,2500}updateAdminUserStatus/);
  assert.match(page, /canWrite\("user:write"\)[\s\S]{0,3000}revokeAdminRefreshTokens/);
  assert.match(page, /canWrite\("mastery:write"\)[\s\S]{0,1600}reEvaluateAdminMastery/);
  assert.match(page, /canWrite\("knowledge_base:write"\)[\s\S]{0,1800}rebuildAdminNotebookKnowledge/);
  assert.match(page, /canWrite\("chat_job:write"\)[\s\S]{0,1200}retryAdminChatAsyncJob/);
  assert.match(page, /canWrite\("question:write"\) && \(/);
  assert.match(page, /async function handleImportQuestions\(\)[\s\S]{0,900}importAdminQuestions/);
  assert.match(page, /async function handleRetireQuestion\(\)[\s\S]{0,500}retireAdminQuestion/);
}

function testAdminWriteActionsOnlyRunThroughConfirmationFlow() {
  const page = read("app/admin/page.tsx");
  const pageWithoutApiImport = page.replace(/import \{[\s\S]*?\} from "@\/lib\/api";/, "");
  const writeFunctions = [
    "updateAdminUserStatus",
    "revokeAdminRefreshTokens",
    "retryAdminChatAsyncJob",
    "rebuildAdminNotebookKnowledge",
    "reEvaluateAdminMastery",
    "importAdminQuestions",
    "retireAdminQuestion",
  ];

  assert.match(page, /async function runAdminAction\(label: string, action: \(\) => Promise<unknown>\)[\s\S]{0,180}window\.confirm/);
  assert.match(page, /该操作会写入管理员审计日志/);

  for (const functionName of writeFunctions) {
    const references = [...pageWithoutApiImport.matchAll(new RegExp(`\\b${functionName}\\b`, "g"))];
    assert.equal(references.length, 1, `${functionName} should only be referenced once outside imports`);
    assert.match(
      pageWithoutApiImport,
      new RegExp(`runAdminAction\\([\\s\\S]{0,850}\\b${functionName}\\b`),
      `${functionName} must be called through runAdminAction`
    );
  }
}

function testRootShellKeepsAdminDesktopLayoutSeparate() {
  const shell = read("components/AppShell.tsx");
  const layout = read("app/layout.tsx");

  assert.match(shell, /pathname\.startsWith\("\/admin"\)/);
  assert.match(shell, /max-w-md/);
  assert.match(layout, /<AppShell>/);
}

function main() {
  testAdminRouteIsProtected();
  testAdminApiClientStaysOutOfPublicContract();
  testAdminApiTypesStayHandWrittenOutsideGeneratedPublicContract();
  testAdminApiResponseTypesAvoidLooseDynamicShapes();
  testAdminWriteApiClientUsesExplicitWriteMethods();
  testFrontendAdminPathsStayCoveredByPrivateContract();
  testAdminPageUsesSafeAuditSummary();
  testAdminPageOnlyUsesCentralAdminApiClient();
  testAdminGatedPublicMutationWrappersStayOutOfUserFacingUi();
  testAdminGatedPublicMutationsStayOutOfH5SmokeAndCutoverScripts();
  testAdminWriteActionsArePermissionScoped();
  testAdminWriteActionsOnlyRunThroughConfirmationFlow();
  testRootShellKeepsAdminDesktopLayoutSeparate();
  console.log("Admin console static contract tests passed");
}

main();
