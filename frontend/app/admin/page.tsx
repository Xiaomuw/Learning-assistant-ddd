"use client";

import type { ComponentType } from "react";
import { useEffect, useMemo, useState } from "react";
import {
  Activity,
  AlertTriangle,
  BookOpenCheck,
  ClipboardList,
  DatabaseZap,
  Gauge,
  LockKeyhole,
  RefreshCw,
  ServerCog,
  ShieldCheck,
  Users,
} from "lucide-react";
import {
  createAdminNotebook,
  deleteAdminNotebook,
  fetchAdminAuditLogs,
  fetchAdminChatAsyncJobDetail,
  fetchAdminChatAsyncJobs,
  fetchAdminDashboard,
  fetchAdminGraphRunDetail,
  fetchAdminGraphRuns,
  fetchAdminLangSmithHealth,
  fetchAdminMe,
  fetchAdminModelHealth,
  fetchAdminNodeRuns,
  fetchAdminNotebooks,
  fetchAdminToolRuns,
  fetchAdminUserDetail,
  fetchAdminUsers,
  generateAdminNotebookKnowledge,
  importAdminQuestions,
  rebuildAdminNotebookKnowledge,
  reEvaluateAdminMastery,
  retireAdminQuestion,
  retryAdminChatAsyncJob,
  revokeAdminRefreshTokens,
  updateAdminNotebook,
  updateAdminModelConfig,
  updateAdminUserStatus,
  type AdminAuditLogRecord,
  type AdminChatAsyncJobDetailResponse,
  type AdminChatAsyncJobListItem,
  type AdminDashboardResponse,
  type AdminGraphRunDetailResponse,
  type AdminGraphRunListItem,
  type AdminLangSmithHealthResponse,
  type AdminMeResponse,
  type AdminModelHealthResponse,
  type AdminNodeRunListItem,
  type AdminNotebookKnowledgeStatus,
  type AdminResourceSummary,
  type AdminToolRunListItem,
  type AdminUserDetailResponse,
  type AdminUserListItem,
} from "@/lib/api";

type AdminPageState = {
  me: AdminMeResponse | null;
  dashboard: AdminDashboardResponse | null;
  auditLogs: AdminAuditLogRecord[];
  users: AdminUserListItem[];
  notebooks: AdminNotebookKnowledgeStatus[];
  chatJobs: AdminChatAsyncJobListItem[];
  graphRuns: AdminGraphRunListItem[];
  modelHealth: AdminModelHealthResponse | null;
  langsmithHealth: AdminLangSmithHealthResponse | null;
};

const EMPTY_STATE: AdminPageState = {
  me: null,
  dashboard: null,
  auditLogs: [],
  users: [],
  notebooks: [],
  chatJobs: [],
  graphRuns: [],
  modelHealth: null,
  langsmithHealth: null,
};

type DashboardKey = keyof Pick<
  AdminDashboardResponse,
  "users" | "notebooks" | "chat_async_jobs" | "graph_runs" | "node_runs" | "tool_runs"
>;

const DASHBOARD_CARDS: Array<{
  key: DashboardKey;
  title: string;
  eyebrow: string;
  tone: string;
  icon: ComponentType<{ className?: string }>;
}> = [
  { key: "users", title: "用户", eyebrow: "identity", tone: "bg-[#facc15]", icon: Users },
  { key: "notebooks", title: "Notebook", eyebrow: "knowledge", tone: "bg-[#93c5fd]", icon: BookOpenCheck },
  { key: "chat_async_jobs", title: "Chat Jobs", eyebrow: "delivery", tone: "bg-[#fca5a5]", icon: Activity },
  { key: "graph_runs", title: "Graph Runs", eyebrow: "orchestration", tone: "bg-[#86efac]", icon: Gauge },
  { key: "node_runs", title: "Node Runs", eyebrow: "workflow", tone: "bg-[#fde68a]", icon: ServerCog },
  { key: "tool_runs", title: "Tool Runs", eyebrow: "tools", tone: "bg-[#bae6fd]", icon: DatabaseZap },
];

function statusRows(summary: AdminResourceSummary | undefined) {
  const entries = Object.entries(summary?.by_status ?? {});
  return entries.length > 0 ? entries.slice(0, 4) : [["none", 0] as [string, number]];
}

function formatDateTime(value: string | undefined) {
  if (!value) {
    return "暂无";
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return "暂无";
  }
  return date.toLocaleString("zh-CN", {
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function payloadSummary(payload: Record<string, unknown>) {
  const keys = Object.keys(payload).reduce<string[]>((items, key) => {
    const normalized = key
      .replace(/([a-z0-9])([A-Z])/g, "$1_$2")
      .replace(/[^a-zA-Z0-9]+/g, "_")
      .replace(/^_+|_+$/g, "")
      .toLowerCase();
    const tokens = normalized.split("_").filter(Boolean);
    const compact = tokens.join("");
    const safeKey =
      normalized.includes("api_key") ||
      compact.includes("apikey") ||
      normalized.includes("reasoning_content") ||
      normalized.includes("tool_input") ||
      tokens.some((token) =>
        [
          "answer",
          "answers",
          "authorization",
          "cookie",
          "input",
          "inputs",
          "key",
          "keys",
          "message",
          "messages",
          "output",
          "outputs",
          "password",
          "passwords",
          "prompt",
          "prompts",
          "question",
          "questions",
          "secret",
          "secrets",
          "token",
          "tokens",
        ].includes(token)
      )
        ? "[redacted_key]"
        : key;
    return items.includes(safeKey) ? items : [...items, safeKey];
  }, []);
  return keys.length > 0 ? keys.slice(0, 6).join(", ") : "no payload";
}

function statusTone(status: string | undefined) {
  const normalized = String(status ?? "").toLowerCase();
  if (["completed", "active", "ok", "ready", "success", "healthy"].includes(normalized)) {
    return "bg-[#86efac]";
  }
  if (["failed", "disabled", "error", "unhealthy"].includes(normalized)) {
    return "bg-[#fca5a5]";
  }
  if (["pending", "running", "learning", "partial", "sparse"].includes(normalized)) {
    return "bg-[#fde68a]";
  }
  return "bg-white";
}

function booleanLabel(value: boolean | undefined) {
  if (value === true) {
    return "yes";
  }
  if (value === false) {
    return "no";
  }
  return "unknown";
}

function graphRunId(run: AdminGraphRunListItem) {
  return run.id;
}

function keyListSummary(keys: string[] | undefined) {
  if (!keys || keys.length === 0) {
    return "none";
  }
  return keys.slice(0, 8).join(", ");
}

function safeAdminErrorMessage(error: unknown, fallback: string) {
  const rawMessage = error instanceof Error ? error.message.trim() : "";
  if (!rawMessage) {
    return fallback;
  }
  const lower = rawMessage.toLowerCase();
  const hasSensitiveMarker = [
    "api_key",
    "apikey",
    "authorization",
    "bearer ",
    "password",
    "secret",
    "token",
  ].some((marker) => lower.includes(marker));
  return hasSensitiveMarker ? `${fallback}（错误详情已隐藏）` : rawMessage;
}

function safeAdminNoticeMessage(value: unknown, fallback: string) {
  const rawMessage = typeof value === "string" ? value.trim() : "";
  if (!rawMessage) {
    return fallback;
  }
  const lower = rawMessage.toLowerCase();
  const hasSensitiveMarker = [
    "api_key",
    "apikey",
    "authorization",
    "bearer ",
    "password",
    "secret",
    "token",
  ].some((marker) => lower.includes(marker));
  return hasSensitiveMarker ? fallback : rawMessage;
}

export default function AdminConsolePage() {
  const [state, setState] = useState<AdminPageState>(EMPTY_STATE);
  const [isLoading, setIsLoading] = useState(true);
  const [isActionRunning, setIsActionRunning] = useState(false);
  const [error, setError] = useState("");
  const [actionMessage, setActionMessage] = useState("");
  const [selectedUserDetail, setSelectedUserDetail] = useState<AdminUserDetailResponse | null>(null);
  const [selectedChatJobDetail, setSelectedChatJobDetail] = useState<AdminChatAsyncJobDetailResponse | null>(null);
  const [selectedGraphRunDetail, setSelectedGraphRunDetail] = useState<AdminGraphRunDetailResponse | null>(null);
  const [selectedNodeRuns, setSelectedNodeRuns] = useState<AdminNodeRunListItem[]>([]);
  const [selectedToolRuns, setSelectedToolRuns] = useState<AdminToolRunListItem[]>([]);
  const [questionImportText, setQuestionImportText] = useState("[]");
  const [questionRetireId, setQuestionRetireId] = useState("");
  const [modelDraft, setModelDraft] = useState("");
  const [notebookCreateName, setNotebookCreateName] = useState("");
  const [notebookCreateIcon, setNotebookCreateIcon] = useState("📚");
  const [notebookCreateDescription, setNotebookCreateDescription] = useState("");
  const [notebookTargetId, setNotebookTargetId] = useState("");
  const [notebookUpdateName, setNotebookUpdateName] = useState("");
  const [notebookUpdateIcon, setNotebookUpdateIcon] = useState("📚");
  const [notebookUpdateDescription, setNotebookUpdateDescription] = useState("");

  async function loadAdminState() {
    setIsLoading(true);
    setError("");
    try {
      const [
        me,
        dashboard,
        auditLogs,
        users,
        notebooks,
        chatJobs,
        graphRuns,
        modelHealth,
        langsmithHealth,
      ] = await Promise.all([
        fetchAdminMe(),
        fetchAdminDashboard(),
        fetchAdminAuditLogs(20),
        fetchAdminUsers(8),
        fetchAdminNotebooks(),
        fetchAdminChatAsyncJobs(8),
        fetchAdminGraphRuns(8),
        fetchAdminModelHealth(),
        fetchAdminLangSmithHealth(),
      ]);
      setState({
        me,
        dashboard,
        auditLogs: auditLogs.logs,
        users: users.users,
        notebooks: notebooks.notebooks,
        chatJobs: chatJobs.jobs,
        graphRuns: graphRuns.graph_runs,
        modelHealth,
        langsmithHealth,
      });
      setModelDraft(modelHealth.chat_model);
    } catch (err) {
      setError(safeAdminErrorMessage(err, "管理员后台加载失败"));
      setState(EMPTY_STATE);
    } finally {
      setIsLoading(false);
    }
  }

  useEffect(() => {
    void loadAdminState();
  }, []);

  const permissions = useMemo(() => state.me?.permissions ?? [], [state.me?.permissions]);
  const enabledWritePermissions = useMemo(
    () => permissions.filter((permission) => permission.endsWith(":write")),
    [permissions]
  );
  const canWrite = (permission: string) => permissions.includes(permission);

  async function runAdminAction(label: string, action: () => Promise<unknown>) {
    if (!window.confirm(`确认执行「${label}」？该操作会写入管理员审计日志。`)) {
      return;
    }
    setIsActionRunning(true);
    setActionMessage("");
    setError("");
    try {
      const result = await action();
      await loadAdminState();
      setActionMessage(safeAdminNoticeMessage(result, `${label}已完成`));
    } catch (err) {
      setError(safeAdminErrorMessage(err, `${label}失败`));
    } finally {
      setIsActionRunning(false);
    }
  }

  async function loadUserDetail(userId: string) {
    setError("");
    try {
      const detail = await fetchAdminUserDetail(userId);
      setSelectedUserDetail(detail);
    } catch (err) {
      setError(safeAdminErrorMessage(err, "用户详情加载失败"));
    }
  }

  async function loadChatJobDetail(jobId: string) {
    setError("");
    try {
      const detail = await fetchAdminChatAsyncJobDetail(jobId);
      setSelectedChatJobDetail(detail);
    } catch (err) {
      setError(safeAdminErrorMessage(err, "Chat job 详情加载失败"));
    }
  }

  async function loadGraphRunDetail(selectedId: string) {
    setError("");
    try {
      const [detail, nodeRuns, toolRuns] = await Promise.all([
        fetchAdminGraphRunDetail(selectedId),
        fetchAdminNodeRuns(selectedId, 8),
        fetchAdminToolRuns(selectedId, 8),
      ]);
      setSelectedGraphRunDetail(detail);
      setSelectedNodeRuns(nodeRuns.node_runs);
      setSelectedToolRuns(toolRuns.tool_runs);
    } catch (err) {
      setError(safeAdminErrorMessage(err, "Graph run 详情加载失败"));
    }
  }

  function parseQuestionImportItems() {
    try {
      const parsed = JSON.parse(questionImportText);
      if (!Array.isArray(parsed)) {
        setError("导入题目 JSON 必须是数组。");
        return null;
      }
      if (!parsed.every((item) => item && typeof item === "object" && !Array.isArray(item))) {
        setError("导入题目数组中的每一项都必须是对象。");
        return null;
      }
      return parsed as Array<Record<string, unknown>>;
    } catch {
      setError("导入题目 JSON 格式不合法。");
      return null;
    }
  }

  async function handleImportQuestions() {
    const items = parseQuestionImportItems();
    if (!items) {
      return;
    }
    await runAdminAction("导入题目", async () => {
      const result = await importAdminQuestions(items, {
        onConflict: "skip",
        sourceFile: "admin-console-inline",
      });
      return `导入题目已完成：total=${result.total}, inserted=${result.inserted}, updated=${result.updated}, skipped=${result.skipped}`;
    });
  }

  async function handleRetireQuestion() {
    const questionId = questionRetireId.trim();
    if (!questionId) {
      setError("请输入要下架的 question_id。");
      return;
    }
    await runAdminAction("下架题目", () => retireAdminQuestion(questionId));
  }

  async function handleUpdateModelConfig() {
    const nextModel = modelDraft.trim();
    if (!nextModel) {
      setError("请输入要切换的模型 ID。");
      return;
    }
    await runAdminAction("切换聊天模型", () => updateAdminModelConfig(nextModel));
  }

  async function handleCreateAdminNotebook() {
    const name = notebookCreateName.trim();
    if (!name) {
      setError("请输入 notebook 名称。");
      return;
    }
    await runAdminAction("创建 notebook", async () => {
      const result = await createAdminNotebook({
        name,
        icon: notebookCreateIcon.trim() || "📚",
        description: notebookCreateDescription.trim(),
      });
      setNotebookCreateName("");
      setNotebookCreateIcon("📚");
      setNotebookCreateDescription("");
      return `notebook 已创建：${result.subject_id}`;
    });
  }

  async function handleUpdateAdminNotebook() {
    const subjectId = notebookTargetId.trim();
    const name = notebookUpdateName.trim();
    if (!subjectId || !name) {
      setError("请输入 notebook ID 和更新后的名称。");
      return;
    }
    await runAdminAction("更新 notebook", async () => {
      const result = await updateAdminNotebook(subjectId, {
        name,
        icon: notebookUpdateIcon.trim() || "📚",
        description: notebookUpdateDescription.trim(),
      });
      return `notebook 已更新：${result.subject_id}`;
    });
  }

  async function handleDeleteAdminNotebook(subjectId: string = notebookTargetId) {
    const targetId = subjectId.trim();
    if (!targetId) {
      setError("请输入要删除的 notebook ID。");
      return;
    }
    await runAdminAction("删除 notebook", () => deleteAdminNotebook(targetId));
  }

  async function handleGenerateAdminNotebookKnowledge(subjectId: string = notebookTargetId) {
    const targetId = subjectId.trim();
    if (!targetId) {
      setError("请输入要生成知识框架的 notebook ID。");
      return;
    }
    await runAdminAction("生成 notebook 知识框架", () => generateAdminNotebookKnowledge(targetId));
  }

  return (
    <main className="relative min-h-[100dvh] overflow-hidden px-4 py-5 md:px-8 lg:px-10">
      <div className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_15%_10%,rgba(250,204,21,0.32),transparent_28%),radial-gradient(circle_at_82%_18%,rgba(147,197,253,0.36),transparent_30%),linear-gradient(135deg,rgba(30,41,59,0.08)_0,transparent_42%)]" />
      <div className="relative mx-auto flex max-w-7xl flex-col gap-5">
        <section className="neo-card bg-white p-5 md:p-7">
          <div className="flex flex-col gap-5 lg:flex-row lg:items-end lg:justify-between">
            <div className="space-y-4">
              <div className="inline-flex items-center gap-2 rounded-full border-[3px] border-neo-ink bg-[#1e293b] px-4 py-2 text-xs font-black uppercase tracking-[0.2em] text-white shadow-neo-sm">
                <ShieldCheck className="h-4 w-4" />
                Admin Console
              </div>
              <div>
                <p className="neo-label">低耦合运维后台</p>
                <h1 className="mt-2 max-w-3xl text-4xl font-black leading-none tracking-[-0.04em] md:text-6xl">
                  审计优先，
                  <span className="block text-[#0f766e]">不绕边界。</span>
                </h1>
              </div>
              <p className="max-w-2xl text-sm font-bold leading-7 text-neo-ink/70 md:text-base">
                聚合 `/api/admin/*` 的只读状态和审计线索。写操作仍由后端 admin service 调用既有业务 application service，并写入审计日志。
              </p>
            </div>
            <div className="neo-card-muted min-w-72 p-4">
              <div className="flex items-center gap-3">
                <div className="flex h-12 w-12 items-center justify-center rounded-2xl border-[3px] border-neo-ink bg-white">
                  <LockKeyhole className="h-6 w-6" />
                </div>
                <div>
                  <p className="neo-label">当前管理员</p>
                  <p className="text-lg font-black">{state.me?.user.email ?? "加载中"}</p>
                  <p className="text-xs font-black uppercase tracking-[0.18em] text-neo-ink/60">
                    {state.me?.role ?? "pending"}
                  </p>
                </div>
              </div>
              <div className="mt-4 flex flex-wrap gap-2">
                {(permissions.length ? permissions : ["pending"]).slice(0, 6).map((permission) => (
                  <span key={permission} className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[11px] font-black">
                    {permission}
                  </span>
                ))}
              </div>
              <div className="mt-3 rounded-2xl border-2 border-neo-ink bg-white p-3 text-xs font-black">
                <p className="uppercase tracking-[0.16em] text-neo-ink/50">写权限状态</p>
                <p className="mt-1 break-words">
                  {enabledWritePermissions.length > 0 ? enabledWritePermissions.join(", ") : "read-only / admin:read only"}
                </p>
                <p className="mt-2 leading-5 text-neo-ink/60">
                  无对应写权限的运维按钮会隐藏；后端仍会在 `/api/admin/*` 上做权限校验。
                </p>
              </div>
            </div>
          </div>
        </section>

        {error && (
          <section className="neo-card-accent p-4">
            <div className="flex items-center gap-3 font-black">
              <AlertTriangle className="h-5 w-5" />
              {error}
            </div>
          </section>
        )}

        {actionMessage && (
          <section className="neo-card bg-[#86efac] p-4">
            <div className="flex items-center gap-3 font-black">
              <ShieldCheck className="h-5 w-5" />
              {actionMessage}
            </div>
          </section>
        )}

        <section className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
          {DASHBOARD_CARDS.map((card, index) => {
            const summary = state.dashboard?.[card.key];
            const Icon = card.icon;
            return (
              <article
                key={card.key}
                className={`neo-card p-5 ${card.tone} animate-stamp-in`}
                style={{ animationDelay: `${index * 35}ms` }}
              >
                <div className="flex items-start justify-between gap-4">
                  <div>
                    <p className="neo-label">{card.eyebrow}</p>
                    <h2 className="mt-2 text-2xl font-black">{card.title}</h2>
                  </div>
                  <div className="flex h-12 w-12 items-center justify-center rounded-2xl border-[3px] border-neo-ink bg-white shadow-neo-sm">
                    <Icon className="h-6 w-6" />
                  </div>
                </div>
                <p className="mt-5 text-5xl font-black tracking-[-0.06em]">
                  {isLoading ? "..." : summary?.total ?? 0}
                </p>
                <div className="mt-4 grid gap-2">
                  {statusRows(summary).map(([status, count]) => (
                    <div key={status} className="flex items-center justify-between rounded-2xl border-2 border-neo-ink bg-white/70 px-3 py-2 text-sm font-black">
                      <span>{status}</span>
                      <span>{count}</span>
                    </div>
                  ))}
                </div>
              </article>
            );
          })}
        </section>

        <section className="grid gap-5 xl:grid-cols-[0.85fr_1.15fr]">
          <article className="neo-card bg-white p-5">
            <div className="flex items-center gap-3">
              <div className="flex h-12 w-12 items-center justify-center rounded-2xl border-[3px] border-neo-ink bg-[#86efac] shadow-neo-sm">
                <ServerCog className="h-6 w-6" />
              </div>
              <div>
                <p className="neo-label">Health checks</p>
                <h2 className="text-2xl font-black">模型与 LangSmith</h2>
              </div>
            </div>
            <div className="mt-5 grid gap-3 md:grid-cols-2 xl:grid-cols-1">
              <div className="rounded-[1.35rem] border-[3px] border-neo-ink bg-[#bae6fd] p-4">
                <p className="neo-label">Model</p>
                <p className="mt-2 text-xl font-black">
                  {state.modelHealth?.chat_model ?? "unknown"}
                </p>
                <div className="mt-3 grid grid-cols-2 gap-2 text-xs font-black">
                  <span className="rounded-full border-2 border-neo-ink bg-white px-3 py-2">
                    ok: {booleanLabel(state.modelHealth?.chat_model_ok)}
                  </span>
                  <span className="rounded-full border-2 border-neo-ink bg-white px-3 py-2">
                    switch: {booleanLabel(state.modelHealth?.model_switching_enabled)}
                  </span>
                </div>
                {canWrite("model_config:write") ? (
                  <div className="mt-4 grid gap-2">
                    <label className="neo-label" htmlFor="admin-model-id">
                      Admin model switch
                    </label>
                    <input
                      id="admin-model-id"
                      className="rounded-xl border-[3px] border-neo-ink bg-white px-3 py-2 text-sm font-black outline-none"
                      value={modelDraft}
                      onChange={(event) => setModelDraft(event.target.value)}
                      placeholder="model id"
                    />
                    <button
                      className="neo-button bg-[#fb7185] text-white disabled:cursor-not-allowed disabled:opacity-50"
                      disabled={isActionRunning || !modelDraft.trim()}
                      onClick={handleUpdateModelConfig}
                    >
                      Switch model
                    </button>
                  </div>
                ) : null}
              </div>
              <div className="rounded-[1.35rem] border-[3px] border-neo-ink bg-[#fde68a] p-4">
                <p className="neo-label">LangSmith</p>
                <p className="mt-2 text-xl font-black">
                  {state.langsmithHealth?.status ?? "unknown"}
                </p>
                <div className="mt-3 grid grid-cols-2 gap-2 text-xs font-black">
                  <span className="rounded-full border-2 border-neo-ink bg-white px-3 py-2">
                    client: {booleanLabel(state.langsmithHealth?.client_ready)}
                  </span>
                  <span className="rounded-full border-2 border-neo-ink bg-white px-3 py-2">
                    key: {booleanLabel(state.langsmithHealth?.has_api_key)}
                  </span>
                </div>
              </div>
            </div>
          </article>

          <article className="neo-card bg-white p-5">
            <div className="flex items-center justify-between gap-4 border-b-[3px] border-neo-ink pb-4">
              <div>
                <p className="neo-label">Read models</p>
                <h2 className="text-2xl font-black">用户与 Notebook</h2>
              </div>
              <span className="rounded-full border-2 border-neo-ink bg-[#facc15] px-3 py-1 text-xs font-black">
                safe summaries
              </span>
            </div>
            <div className="mt-4 grid gap-4 lg:grid-cols-2">
              <div className="space-y-2">
                <p className="neo-label">最近用户</p>
                {state.users.map((user) => (
                  <div key={user.id} className="rounded-2xl border-2 border-neo-ink bg-[#fffdf8] px-3 py-2 text-sm font-bold">
                    <div className="flex items-center justify-between gap-3">
                      <span className="truncate">{user.email}</span>
                      <span className={`rounded-full border-2 border-neo-ink px-2 py-1 text-[10px] font-black ${statusTone(user.status)}`}>
                        {user.status}
                      </span>
                    </div>
                    {(canWrite("user:write") || canWrite("mastery:write")) && (
                      <div className="mt-2 flex flex-wrap gap-2">
                        {canWrite("user:write") && (
                          <>
                            <button
                              className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[10px] font-black disabled:opacity-50"
                              type="button"
                              disabled={isActionRunning}
                              onClick={() =>
                                void runAdminAction(
                                  user.status === "disabled" ? "启用用户" : "禁用用户",
                                  () => updateAdminUserStatus(user.id, user.status === "disabled" ? "active" : "disabled")
                                )
                              }
                            >
                              {user.status === "disabled" ? "启用" : "禁用"}
                            </button>
                            <button
                              className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[10px] font-black disabled:opacity-50"
                              type="button"
                              disabled={isActionRunning}
                              onClick={() => void runAdminAction("撤销 refresh token", () => revokeAdminRefreshTokens(user.id))}
                            >
                              撤销 token
                            </button>
                          </>
                        )}
                        {canWrite("mastery:write") && (
                          <button
                            className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[10px] font-black disabled:opacity-50"
                            type="button"
                            disabled={isActionRunning}
                            onClick={() => void runAdminAction("触发 mastery 重评估", () => reEvaluateAdminMastery(user.id))}
                          >
                            重评估
                          </button>
                        )}
                        <button
                          className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[10px] font-black disabled:opacity-50"
                          type="button"
                          disabled={isActionRunning}
                          onClick={() => void loadUserDetail(user.id)}
                        >
                          详情
                        </button>
                      </div>
                    )}
                    {!canWrite("user:write") && !canWrite("mastery:write") && (
                      <button
                        className="mt-2 rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[10px] font-black disabled:opacity-50"
                        type="button"
                        disabled={isActionRunning}
                        onClick={() => void loadUserDetail(user.id)}
                      >
                        查看详情
                      </button>
                    )}
                  </div>
                ))}
                {!isLoading && state.users.length === 0 && (
                  <p className="rounded-2xl border-2 border-neo-ink bg-[#fffdf8] px-3 py-3 text-sm font-black text-neo-ink/60">
                    暂无用户摘要。
                  </p>
                )}
              </div>
              <div className="space-y-2">
                <p className="neo-label">Notebook / 知识库</p>
                {state.notebooks.slice(0, 8).map((notebook) => (
                  <div key={notebook.subject_id} className="rounded-2xl border-2 border-neo-ink bg-[#fffdf8] px-3 py-2 text-sm font-bold">
                    <div className="flex items-center justify-between gap-3">
                      <span className="truncate">{notebook.name || notebook.subject_id}</span>
                      <span className={`rounded-full border-2 border-neo-ink px-2 py-1 text-[10px] font-black ${statusTone(notebook.coverage_level)}`}>
                        {notebook.coverage_level || "unknown"}
                      </span>
                    </div>
                    {canWrite("knowledge_base:write") && (
                      <button
                        className="mt-2 rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-[10px] font-black disabled:opacity-50"
                        type="button"
                        disabled={isActionRunning}
                        onClick={() =>
                          void runAdminAction("重建 notebook 知识库", () => rebuildAdminNotebookKnowledge(notebook.subject_id))
                        }
                      >
                        重建知识库
                      </button>
                    )}
                  </div>
                ))}
                {!isLoading && state.notebooks.length === 0 && (
                  <p className="rounded-2xl border-2 border-neo-ink bg-[#fffdf8] px-3 py-3 text-sm font-black text-neo-ink/60">
                    暂无 notebook 状态。
                  </p>
                )}
              </div>
            </div>
            {selectedUserDetail && (
              <div className="mt-4 rounded-[1.35rem] border-[3px] border-neo-ink bg-[#f8f3e7] p-4">
                <div className="flex flex-col gap-2 md:flex-row md:items-center md:justify-between">
                  <div>
                    <p className="neo-label">用户详情</p>
                    <h3 className="text-xl font-black">{selectedUserDetail.user.email}</h3>
                    <p className="text-xs font-black uppercase tracking-[0.18em] text-neo-ink/60">
                      {selectedUserDetail.user.id}
                    </p>
                  </div>
                  <span className={`self-start rounded-full border-2 border-neo-ink px-3 py-1 text-xs font-black ${statusTone(selectedUserDetail.user.status)}`}>
                    {selectedUserDetail.user.status}
                  </span>
                </div>
                <div className="mt-4 grid gap-2 text-xs font-black md:grid-cols-2 xl:grid-cols-4">
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    refresh tokens: {selectedUserDetail.active_refresh_token_count ?? "unknown"}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    sessions: {selectedUserDetail.chat_session_count ?? "unknown"}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    chat jobs: {selectedUserDetail.chat_async_jobs?.total ?? "unknown"}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    updated: {formatDateTime(selectedUserDetail.user.updated_at)}
                  </span>
                </div>
                <div className="mt-3 rounded-2xl border-2 border-neo-ink bg-white px-3 py-2 text-xs font-black">
                  profile: {selectedUserDetail.profile?.display_name || selectedUserDetail.user.display_name || "unnamed"} · admin role:{" "}
                  {selectedUserDetail.user.admin_role || "none"}
                </div>
              </div>
            )}
          </article>
        </section>

        <section className="grid gap-5 xl:grid-cols-2">
          <article className="neo-card bg-white p-5">
            <div className="border-b-[3px] border-neo-ink pb-4">
              <p className="neo-label">Async delivery</p>
              <h2 className="text-2xl font-black">Chat Async Jobs</h2>
            </div>
            <div className="mt-4 space-y-2">
              {state.chatJobs.map((job) => (
                <div key={job.job_id} className="grid gap-2 rounded-2xl border-2 border-neo-ink bg-[#fffdf8] p-3 text-sm font-bold md:grid-cols-[1fr_auto]">
                  <div className="min-w-0">
                    <p className="truncate font-black">{job.job_id}</p>
                    <p className="text-xs text-neo-ink/60">{job.user_id || "unknown user"} · {formatDateTime(job.created_at)}</p>
                  </div>
                  <span className={`self-start rounded-full border-2 border-neo-ink px-3 py-1 text-xs font-black ${statusTone(job.status)}`}>
                    {job.status}
                  </span>
                  <button
                    className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-xs font-black disabled:opacity-50 md:col-span-2 md:justify-self-start"
                    type="button"
                    disabled={isActionRunning}
                    onClick={() => void loadChatJobDetail(job.job_id)}
                  >
                    查看详情
                  </button>
                  {canWrite("chat_job:write") && job.status === "failed" && (
                    <button
                      className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-xs font-black disabled:opacity-50 md:col-span-2 md:justify-self-start"
                      type="button"
                      disabled={isActionRunning}
                      onClick={() => void runAdminAction("重试失败 chat job", () => retryAdminChatAsyncJob(job.job_id))}
                    >
                      重试失败任务
                    </button>
                  )}
                </div>
              ))}
              {!isLoading && state.chatJobs.length === 0 && (
                <p className="rounded-2xl border-2 border-neo-ink bg-[#fffdf8] px-3 py-3 text-sm font-black text-neo-ink/60">
                  暂无 chat job。
                </p>
              )}
            </div>
            {selectedChatJobDetail && (
              <div className="mt-4 rounded-[1.35rem] border-[3px] border-neo-ink bg-[#f8f3e7] p-4">
                <div className="flex flex-col gap-2 md:flex-row md:items-center md:justify-between">
                  <div className="min-w-0">
                    <p className="neo-label">Chat job 详情</p>
                    <h3 className="truncate text-xl font-black">{selectedChatJobDetail.job.job_id}</h3>
                    <p className="text-xs font-black uppercase tracking-[0.18em] text-neo-ink/60">
                      {selectedChatJobDetail.job.user_id || "unknown user"} · {selectedChatJobDetail.job.route || "unknown route"}
                    </p>
                  </div>
                  <span className={`self-start rounded-full border-2 border-neo-ink px-3 py-1 text-xs font-black ${statusTone(selectedChatJobDetail.job.status)}`}>
                    {selectedChatJobDetail.job.status}
                  </span>
                </div>
                <div className="mt-4 grid gap-2 text-xs font-black md:grid-cols-2">
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    request keys: {keyListSummary(selectedChatJobDetail.request_payload_keys)}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    result keys: {keyListSummary(selectedChatJobDetail.result_keys)}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    error keys: {keyListSummary(selectedChatJobDetail.error_keys)}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    final answer chars: {selectedChatJobDetail.job.final_answer_chars ?? 0}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    session: {selectedChatJobDetail.job.session_id || "unknown"}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    updated: {formatDateTime(selectedChatJobDetail.job.updated_at)}
                  </span>
                </div>
                {selectedChatJobDetail.job.error_code && (
                  <p className="mt-3 rounded-2xl border-2 border-neo-ink bg-white px-3 py-2 text-xs font-black text-neo-ink/70">
                    error code: {selectedChatJobDetail.job.error_code} · error message hidden by admin redaction policy
                  </p>
                )}
              </div>
            )}
          </article>

          <article className="neo-card bg-white p-5">
            <div className="border-b-[3px] border-neo-ink pb-4">
              <p className="neo-label">Graph observability</p>
              <h2 className="text-2xl font-black">Graph Runs</h2>
            </div>
            <div className="mt-4 space-y-2">
              {state.graphRuns.map((run) => (
                <div key={graphRunId(run)} className="grid gap-2 rounded-2xl border-2 border-neo-ink bg-[#fffdf8] p-3 text-sm font-bold md:grid-cols-[1fr_auto]">
                  <div className="min-w-0">
                    <p className="truncate font-black">{graphRunId(run)}</p>
                    <p className="text-xs text-neo-ink/60">
                      {run.graph_type || "graph"} · {run.subject_id || "general"} · {formatDateTime(run.started_at || run.created_at)}
                    </p>
                  </div>
                  <span className={`self-start rounded-full border-2 border-neo-ink px-3 py-1 text-xs font-black ${statusTone(run.status)}`}>
                    {run.status}
                  </span>
                  <button
                    className="rounded-full border-2 border-neo-ink bg-white px-3 py-1 text-xs font-black disabled:opacity-50 md:col-span-2 md:justify-self-start"
                    type="button"
                    disabled={isActionRunning}
                    onClick={() => void loadGraphRunDetail(graphRunId(run))}
                  >
                    查看 node/tool
                  </button>
                </div>
              ))}
              {!isLoading && state.graphRuns.length === 0 && (
                <p className="rounded-2xl border-2 border-neo-ink bg-[#fffdf8] px-3 py-3 text-sm font-black text-neo-ink/60">
                  暂无 graph run。
                </p>
              )}
            </div>
            {selectedGraphRunDetail && (
              <div className="mt-4 rounded-[1.35rem] border-[3px] border-neo-ink bg-[#f8f3e7] p-4">
                <div className="flex flex-col gap-2 md:flex-row md:items-center md:justify-between">
                  <div className="min-w-0">
                    <p className="neo-label">Graph run 详情</p>
                    <h3 className="truncate text-xl font-black">{graphRunId(selectedGraphRunDetail.graph_run)}</h3>
                    <p className="text-xs font-black uppercase tracking-[0.18em] text-neo-ink/60">
                      {selectedGraphRunDetail.graph_run.graph_type || "graph"} · {selectedGraphRunDetail.graph_run.subject_id || "general"}
                    </p>
                  </div>
                  <span className={`self-start rounded-full border-2 border-neo-ink px-3 py-1 text-xs font-black ${statusTone(selectedGraphRunDetail.graph_run.status)}`}>
                    {selectedGraphRunDetail.graph_run.status}
                  </span>
                </div>
                <div className="mt-4 grid gap-2 text-xs font-black md:grid-cols-2">
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    metadata keys: {keyListSummary(selectedGraphRunDetail.metadata_keys)}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    input keys: {keyListSummary(selectedGraphRunDetail.inputs_summary_keys)}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    output keys: {keyListSummary(selectedGraphRunDetail.outputs_summary_keys)}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    latency: {selectedGraphRunDetail.graph_run.latency_ms ?? 0}ms
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    node runs: {selectedGraphRunDetail.graph_run.node_run_count ?? selectedNodeRuns.length}
                  </span>
                  <span className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2">
                    tool runs: {selectedGraphRunDetail.graph_run.tool_run_count ?? selectedToolRuns.length}
                  </span>
                </div>
                <div className="mt-4 grid gap-3 lg:grid-cols-2">
                  <div>
                    <p className="neo-label">Node runs</p>
                    <div className="mt-2 space-y-2">
                      {selectedNodeRuns.map((nodeRun) => (
                        <div key={nodeRun.id} className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2 text-xs font-black">
                          <div className="flex items-center justify-between gap-2">
                            <span className="truncate">{nodeRun.node_name || nodeRun.id}</span>
                            <span className={`rounded-full border-2 border-neo-ink px-2 py-1 ${statusTone(nodeRun.status)}`}>
                              {nodeRun.status}
                            </span>
                          </div>
                          <p className="mt-1 text-neo-ink/60">
                            input: {booleanLabel(nodeRun.has_input_summary)} · output: {booleanLabel(nodeRun.has_output_summary)} · {nodeRun.latency_ms ?? 0}ms
                          </p>
                        </div>
                      ))}
                      {selectedNodeRuns.length === 0 && (
                        <p className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2 text-xs font-black text-neo-ink/60">
                          暂无 node run 摘要。
                        </p>
                      )}
                    </div>
                  </div>
                  <div>
                    <p className="neo-label">Tool runs</p>
                    <div className="mt-2 space-y-2">
                      {selectedToolRuns.map((toolRun) => (
                        <div key={toolRun.id} className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2 text-xs font-black">
                          <div className="flex items-center justify-between gap-2">
                            <span className="truncate">{toolRun.tool_id || toolRun.capability || toolRun.id}</span>
                            <span className={`rounded-full border-2 border-neo-ink px-2 py-1 ${statusTone(toolRun.status)}`}>
                              {toolRun.status}
                            </span>
                          </div>
                          <p className="mt-1 text-neo-ink/60">
                            {toolRun.provider || "unknown"} · evidence refs: {toolRun.evidence_ref_count ?? 0} · {toolRun.latency_ms ?? 0}ms
                          </p>
                        </div>
                      ))}
                      {selectedToolRuns.length === 0 && (
                        <p className="rounded-2xl border-2 border-neo-ink bg-white px-3 py-2 text-xs font-black text-neo-ink/60">
                          暂无 tool run 摘要。
                        </p>
                      )}
                    </div>
                  </div>
                </div>
              </div>
            )}
          </article>
        </section>

        {canWrite("question:write") && (
          <section className="neo-card bg-white p-5">
            <div className="flex flex-col gap-3 border-b-[3px] border-neo-ink pb-4 lg:flex-row lg:items-center lg:justify-between">
              <div>
                <p className="neo-label">Question ops</p>
                <h2 className="text-2xl font-black">题目导入与下架</h2>
              </div>
              <span className="rounded-full border-2 border-neo-ink bg-[#facc15] px-3 py-1 text-xs font-black">
                question:write
              </span>
            </div>
            <div className="mt-4 grid gap-4 lg:grid-cols-[1.2fr_0.8fr]">
              <div className="space-y-3">
                <label className="neo-label" htmlFor="admin-question-import">
                  导入题目 JSON 数组
                </label>
                <textarea
                  id="admin-question-import"
                  className="min-h-44 w-full rounded-[1.35rem] border-[3px] border-neo-ink bg-[#fffdf8] p-4 font-mono text-xs font-bold outline-none focus:bg-white"
                  value={questionImportText}
                  onChange={(event) => setQuestionImportText(event.target.value)}
                  spellCheck={false}
                />
                <button
                  className="neo-button"
                  type="button"
                  disabled={isActionRunning}
                  onClick={() => void handleImportQuestions()}
                >
                  导入题目
                </button>
                <p className="text-xs font-bold leading-5 text-neo-ink/60">
                  页面不会展示题干或解析内容；后端审计只记录导入计数、source_file 和冲突策略。
                </p>
              </div>
              <div className="space-y-3">
                <label className="neo-label" htmlFor="admin-question-retire">
                  下架 question_id
                </label>
                <input
                  id="admin-question-retire"
                  className="neo-input"
                  value={questionRetireId}
                  onChange={(event) => setQuestionRetireId(event.target.value)}
                  placeholder="question_id"
                />
                <button
                  className="neo-button-ghost"
                  type="button"
                  disabled={isActionRunning}
                  onClick={() => void handleRetireQuestion()}
                >
                  下架题目
                </button>
                <div className="rounded-[1.35rem] border-[3px] border-neo-ink bg-[#fde68a] p-4 text-sm font-bold leading-6">
                  下架操作会通过 practice application service 执行，不在前端或 admin 层直接改题库表。
                </div>
              </div>
            </div>
          </section>
        )}

        <section className="grid gap-5 xl:grid-cols-[1.1fr_0.9fr]">
          <article className="neo-card bg-white p-5">
            <div className="flex flex-col gap-3 border-b-[3px] border-neo-ink pb-4 md:flex-row md:items-center md:justify-between">
              <div>
                <p className="neo-label">Audit trail</p>
                <h2 className="text-2xl font-black">最近管理员操作</h2>
              </div>
              <button className="neo-button-ghost" type="button" onClick={() => void loadAdminState()} disabled={isLoading}>
                <RefreshCw className="mr-2 h-4 w-4" />
                刷新
              </button>
            </div>
            <div className="mt-4 overflow-x-auto rounded-[1.5rem] border-[3px] border-neo-ink">
              <div className="min-w-[900px]">
                <div className="grid grid-cols-[0.9fr_1.1fr_0.9fr_0.8fr_0.8fr] gap-3 bg-neo-ink px-4 py-3 text-xs font-black uppercase tracking-[0.16em] text-white">
                  <span>Actor</span>
                  <span>Action</span>
                  <span>Target</span>
                  <span>Payload</span>
                  <span>Time</span>
                </div>
                <div className="max-h-[440px] overflow-auto bg-[#fffdf8]">
                  {state.auditLogs.map((log) => (
                    <div key={log.id} className="grid grid-cols-[0.9fr_1.1fr_0.9fr_0.8fr_0.8fr] gap-3 border-b-2 border-neo-ink/20 px-4 py-3 text-sm font-bold last:border-b-0">
                      <span className="break-words text-xs font-black text-neo-ink/70">{log.actor_user_id}</span>
                      <span className="break-words font-black">{log.action}</span>
                      <span className="break-words">{log.target_type}:{log.target_id || "-"}</span>
                      <span className="break-words text-neo-ink/70">{payloadSummary(log.payload)}</span>
                      <span>{formatDateTime(log.created_at)}</span>
                    </div>
                  ))}
                  {!isLoading && state.auditLogs.length === 0 && (
                    <div className="p-6 text-sm font-black text-neo-ink/60">暂无审计日志。</div>
                  )}
                </div>
              </div>
            </div>
          </article>

          <aside className="neo-card-secondary p-5">
            <div className="flex items-center gap-3">
              <div className="flex h-12 w-12 items-center justify-center rounded-2xl border-[3px] border-neo-ink bg-white shadow-neo-sm">
                <ClipboardList className="h-6 w-6" />
              </div>
              <div>
                <p className="neo-label">Guardrails</p>
                <h2 className="text-2xl font-black">后台边界提醒</h2>
              </div>
            </div>
            <div className="mt-5 space-y-3 text-sm font-bold leading-6">
              <p className="rounded-2xl border-2 border-neo-ink bg-white p-3">
                普通用户接口继续服务 H5/小程序；admin API 不进入 public OpenAPI 合同。
              </p>
              <p className="rounded-2xl border-2 border-neo-ink bg-white p-3">
                tool traces 只允许后台脱敏查看，不注入普通 QA 上下文。
              </p>
              <p className="rounded-2xl border-2 border-neo-ink bg-white p-3">
                写操作必须经过 application service，并记录 actor、action、target 和脱敏 payload。
              </p>
            </div>
            <div className="mt-5 rounded-[1.5rem] border-[3px] border-neo-ink bg-white p-4">
              <p className="neo-label">Snapshot time</p>
              <p className="mt-2 text-xl font-black">
                {formatDateTime(state.dashboard?.generated_at)}
              </p>
            </div>
          </aside>
        </section>
      </div>
    </main>
  );
}
