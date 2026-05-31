import Taro from "@tarojs/taro";
import { clearAuthSession, getAccessToken, getAuthUser, getRefreshToken, isAccessTokenExpired, persistAuthSession, updateAuthTokens } from "@/store/auth";
import { API_BASE, callApiTransport } from "@/services/api-transport";
import {
  DEFAULT_NOTEBOOK_ID,
  type AuthTokenEnvelope,
  type ChatSession,
  type KnowledgeMasteryPayload,
  type LangSmithHealth,
  type LatestQuizPayload,
  type LearningCenterResponse,
  type Memory,
  type ModelConfig,
  type ModelHealth,
  type Notebook,
  type NotebookFileUploadResult,
  type NotebookKnowledgeStatus,
  type NotebookUrlIngestResult,
  type OptionKey,
  type PracticeAttemptResult,
  type PracticePackPayload,
  type PracticePackResponse,
  type PracticeRecommendationPayload,
  type QuizItem,
  type UserProfile
} from "@/types/api";
import {
  KNOWLEDGE_MASTERY_LEVELS,
  MODEL_SWITCHING_STATUSES,
  NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS,
  PRACTICE_ATTEMPT_ANALYSIS_STATUSES,
  buildPublicApiRequest,
  buildPublicApiPath,
  createPublicApiClient,
  type PublicApiErrorBody,
  type PublicApiOperationId
} from "../../../contracts/generated/typescript/runtime";

type PublicApiErrorPayload = Partial<Omit<PublicApiErrorBody<PublicApiOperationId>, "detail">> & {
  detail?: unknown;
  message?: unknown;
};

export function optionalApiBoolean(value: unknown): boolean | undefined {
  if (typeof value === "boolean") {
    return value;
  }
  if (typeof value === "number") {
    if (value === 1) return true;
    if (value === 0) return false;
    return undefined;
  }
  if (typeof value === "string") {
    const normalized = value.trim().toLowerCase();
    if (["true", "1", "yes", "y", "on"].includes(normalized)) return true;
    if (["false", "0", "no", "n", "off"].includes(normalized)) return false;
  }
  return undefined;
}

export function toApiBoolean(value: unknown, fallback = false): boolean {
  return optionalApiBoolean(value) ?? fallback;
}

interface RequestOptions {
  method?: "GET" | "POST" | "PUT" | "DELETE";
  data?: any;
  header?: Record<string, string>;
  timeout?: number;
}

export const publicApiPath = buildPublicApiPath;

function buildHeaders(extraHeader: Record<string, string> = {}) {
  const token = getAccessToken();
  return {
    "Content-Type": "application/json",
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...extraHeader
  };
}

function buildUploadHeaders(extraHeader: Record<string, string> = {}) {
  const token = getAccessToken();
  return {
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...extraHeader
  };
}

function formatApiError(data: unknown, statusCode: number, fallback?: string) {
  const payload =
    data && typeof data === "object"
      ? (data as PublicApiErrorPayload)
      : {};
  if (typeof payload.detail === "string" && payload.detail.trim()) return payload.detail;
  if (payload.detail && typeof payload.detail === "object") {
    const detail = payload.detail as Record<string, unknown>;
    if (typeof detail.message === "string" && detail.message.trim()) return detail.message;
    if (typeof detail.reason === "string" && detail.reason.trim()) return detail.reason;
  }
  if (typeof payload.error === "string" && payload.error.trim()) return payload.error;
  if (typeof payload.reason === "string" && payload.reason.trim()) return payload.reason;
  if (typeof payload.code === "string" && payload.code.trim()) return payload.code;
  if (typeof payload.message === "string" && payload.message.trim()) return payload.message;
  if (fallback && fallback.trim()) return fallback;
  return `请求失败（${statusCode}）`;
}

function toApiCount(value: unknown): number {
  return typeof value === "number" && Number.isFinite(value) ? value : 0;
}

function toStringList(value: unknown[] | undefined): string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === "string")
    : [];
}

function parseUploadData(data: unknown): any {
  if (typeof data !== "string") return data || {};
  const text = data.trim();
  if (!text) return {};
  try {
    return JSON.parse(text);
  } catch {
    return { message: text };
  }
}

function normalizeMemoryPayload(value: unknown): Memory {
  const payload =
    value && typeof value === "object"
      ? (value as Partial<Memory>)
      : {};
  const errorCount =
    payload.error_count && typeof payload.error_count === "object"
      ? Object.fromEntries(
          Object.entries(payload.error_count).map(([key, count]) => [
            key,
            typeof count === "number" && Number.isFinite(count) ? count : 0
          ])
        )
      : {};
  return {
    weak_points: Array.isArray(payload.weak_points)
      ? payload.weak_points.filter((item): item is string => typeof item === "string")
      : [],
    error_count: errorCount,
    recent_topics: Array.isArray(payload.recent_topics)
      ? payload.recent_topics.filter((item): item is string => typeof item === "string")
      : [],
    last_session: typeof payload.last_session === "string" ? payload.last_session : ""
  };
}

function normalizeQuizItems(value: unknown): QuizItem[] {
  return Array.isArray(value) ? (value as QuizItem[]) : [];
}

function normalizeStringRecord(value: unknown): Record<string, string> {
  if (!value || typeof value !== "object") return {};
  return Object.fromEntries(
    Object.entries(value as Record<string, unknown>).map(([key, item]) => [
      key,
      typeof item === "string" ? item : String(item ?? "")
    ])
  );
}

function normalizeOptionKey(value: unknown, fallback: OptionKey = "A"): OptionKey {
  return value === "A" || value === "B" || value === "C" || value === "D" ? value : fallback;
}

const MASTERY_EVALUATION_ANSWER_TYPES = new Set(["mcq", "blank", "short_answer"]);
const KNOWLEDGE_MASTERY_LEVEL_VALUES = new Set<string>(Object.values(KNOWLEDGE_MASTERY_LEVELS));
const MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS = [
  "accuracy",
  "completeness",
  "understanding_depth",
  "confidence",
  "rag_doc_count",
  "low_confidence",
  "issues"
];

const PRACTICE_ATTEMPT_ANALYSIS_STATUS_VALUES = new Set<string>(
  Object.values(PRACTICE_ATTEMPT_ANALYSIS_STATUSES)
);

function normalizePracticeAttemptAnalysisStatus(value: unknown): PracticeAttemptResult["analysis_status"] {
  return typeof value === "string" && PRACTICE_ATTEMPT_ANALYSIS_STATUS_VALUES.has(value)
    ? (value as PracticeAttemptResult["analysis_status"])
    : PRACTICE_ATTEMPT_ANALYSIS_STATUSES.COMPLETED;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function isStringList(value: unknown): value is string[] {
  return Array.isArray(value) && value.every((item) => typeof item === "string");
}

function isFiniteNumber(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value);
}

function hasOwn(value: Record<string, unknown>, key: string): boolean {
  return Object.prototype.hasOwnProperty.call(value, key);
}

function normalizeMasteryEvaluationResult(value: unknown): PracticeAttemptResult["mastery_evaluation"] {
  if (!isRecord(value) || !isRecord(value.score_breakdown)) {
    return null;
  }
  const scoreBreakdown = value.score_breakdown;
  if (
    typeof value.answer_type !== "string" ||
    !MASTERY_EVALUATION_ANSWER_TYPES.has(value.answer_type) ||
    typeof value.mastery_level !== "string" ||
    !KNOWLEDGE_MASTERY_LEVEL_VALUES.has(value.mastery_level) ||
    typeof value.subject_id !== "string" ||
    typeof value.knowledge_point !== "string" ||
    typeof value.normalized_answer !== "string" ||
    typeof value.feedback !== "string" ||
    typeof value.retrieval_diagnosis !== "string" ||
    typeof value.is_correct !== "boolean" ||
    !isFiniteNumber(value.score) ||
    !isFiniteNumber(value.mastery_score) ||
    !Number.isInteger(value.reference_doc_count) ||
    !isStringList(value.weak_points) ||
    !MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS.every((key) => hasOwn(scoreBreakdown, key)) ||
    !isFiniteNumber(scoreBreakdown.accuracy) ||
    !isFiniteNumber(scoreBreakdown.completeness) ||
    !isFiniteNumber(scoreBreakdown.understanding_depth) ||
    !isFiniteNumber(scoreBreakdown.confidence) ||
    !Number.isInteger(scoreBreakdown.rag_doc_count) ||
    typeof scoreBreakdown.low_confidence !== "boolean" ||
    !isStringList(scoreBreakdown.issues)
  ) {
    return null;
  }
  return value as PracticeAttemptResult["mastery_evaluation"];
}

function normalizePracticeAttemptResult(value: unknown): PracticeAttemptResult {
  const payload =
    value && typeof value === "object"
      ? (value as Record<string, unknown>)
      : {};
  const correctOption = normalizeOptionKey(payload.correct_option);
  return {
    is_correct: payload.is_correct === true,
    selected_option:
      payload.selected_option === undefined || payload.selected_option === null
        ? undefined
        : normalizeOptionKey(payload.selected_option, correctOption),
    correct_option: correctOption,
    explanation: typeof payload.explanation === "string" ? payload.explanation : "",
    option_rationales: normalizeStringRecord(payload.option_rationales),
    memory: normalizeMemoryPayload(payload.memory),
    session_memory:
      payload.session_memory && typeof payload.session_memory === "object"
        ? (payload.session_memory as Record<string, any>)
        : null,
    mastery_evaluation: normalizeMasteryEvaluationResult(payload.mastery_evaluation),
    personalized_feedback:
      typeof payload.personalized_feedback === "string" ? payload.personalized_feedback : undefined,
    analysis_status: normalizePracticeAttemptAnalysisStatus(payload.analysis_status)
  };
}

function normalizePracticePackResponse(value: unknown): PracticePackResponse {
  const payload =
    value && typeof value === "object"
      ? (value as Record<string, unknown>)
      : {};
  return {
    subject_id: typeof payload.subject_id === "string" ? payload.subject_id : DEFAULT_NOTEBOOK_ID,
    quiz_request: payload.quiz_request as PracticePackResponse["quiz_request"],
    quiz_clarification:
      payload.quiz_clarification && typeof payload.quiz_clarification === "object"
        ? (payload.quiz_clarification as PracticePackResponse["quiz_clarification"])
        : null,
    items: normalizeQuizItems(payload.items),
    generation_status:
      payload.generation_status && typeof payload.generation_status === "object"
        ? (payload.generation_status as PracticePackResponse["generation_status"])
        : undefined,
    errors: Array.isArray(payload.errors) ? (payload.errors as Array<Record<string, any>>) : undefined,
    message: typeof payload.message === "string" ? payload.message : undefined
  };
}

let refreshPromise: Promise<boolean> | null = null;

export async function refreshAuthSession(): Promise<boolean> {
  if (!refreshPromise) {
    const refreshToken = getRefreshToken();
    if (!refreshToken) return false;

    refreshPromise = publicApiNoRefreshClient.request("wechatMiniRefresh", { body: { refresh_token: refreshToken } })
      .then((payload) => {
        persistAuthSession(payload);
        return true;
      })
      .catch(() => false)
      .finally(() => {
        refreshPromise = null;
      });
  }

  return refreshPromise;
}

export async function request<T>(
  path: string,
  options: RequestOptions = {},
  allowRefresh = true,
  expectedStatuses?: readonly number[]
): Promise<T> {
  const response = await callApiTransport<T>(path, {
    method: options.method || "GET",
    data: options.data,
    header: buildHeaders(options.header),
    timeout: options.timeout
  });

  if (response.statusCode === 401 && allowRefresh) {
    const refreshed = await refreshAuthSession();
    if (refreshed) {
      return request<T>(path, options, false, expectedStatuses);
    }
    clearAuthSession();
    Taro.reLaunch({ url: "/pages/login/index" });
    throw new Error("登录已过期，请重新登录");
  }

  const statusMatchesContract =
    expectedStatuses && expectedStatuses.length > 0
      ? expectedStatuses.includes(response.statusCode)
      : response.statusCode >= 200 && response.statusCode < 300;
  if (!statusMatchesContract) {
    const fallback =
      expectedStatuses && expectedStatuses.length > 0
        ? `Unexpected response status ${response.statusCode} for ${path}; expected ${expectedStatuses.join(", ")}`
        : undefined;
    throw new Error(formatApiError(response.data, response.statusCode, fallback));
  }

  return response.data;
}

const publicApiClient = createPublicApiClient(async ({ path, method, body, successStatuses }) =>
  request(path, {
    method: method as RequestOptions["method"],
    data: body
  }, true, successStatuses)
);

const publicApiNoRefreshClient = createPublicApiClient(async ({ path, method, body, successStatuses }) =>
  request(
    path,
    {
      method: method as RequestOptions["method"],
      data: body
    },
    false,
    successStatuses
  )
);

function normalizeNotebookWire(payload: {
  id: string;
  name: string;
  icon?: string;
  description?: string;
  doc_count?: number;
  created_at?: string | null;
}): Notebook {
  return {
    id: payload.id,
    name: payload.name,
    icon: payload.icon || "📘",
    description: payload.description || "",
    doc_count: toApiCount(payload.doc_count),
    created_at: payload.created_at || ""
  };
}

export async function ensureAuthSession(): Promise<boolean> {
  if (getAuthUser() && getAccessToken() && !isAccessTokenExpired()) {
    return true;
  }
  const refreshed = await refreshAuthSession();
  if (!refreshed) {
    clearAuthSession();
    Taro.reLaunch({ url: "/pages/login/index" });
  }
  return refreshed;
}

export async function loginWithWechatCode(code: string, displayName?: string): Promise<AuthTokenEnvelope> {
  const payload = await publicApiNoRefreshClient.request("wechatMiniLogin", {
    body: {
      code,
      display_name: displayName?.trim() || undefined
    }
  });
  updateAuthTokens(payload);
  persistAuthSession(payload);
  return payload;
}

export function fetchCurrentUser() {
  return publicApiClient.request("me");
}

export function fetchNotebooks(): Promise<Notebook[]> {
  return publicApiClient.request("listNotebooks").then((items) => items.map(normalizeNotebookWire));
}

/**
 * @deprecated Admin-gated legacy public mutation. Ordinary mini-program UI must not call this wrapper.
 */
export function createNotebook(name: string, icon?: string, description?: string): Promise<Notebook> {
  return publicApiClient.request("createNotebook", {
    body: {
      name: name.trim(),
      icon: icon?.trim() || undefined,
      description: description?.trim() || undefined
    }
  }).then(normalizeNotebookWire);
}

/**
 * @deprecated Admin-gated legacy public mutation. Ordinary mini-program UI must not call this wrapper.
 */
export function updateNotebook(
  notebookId: string,
  payload: Partial<Pick<Notebook, "name" | "icon" | "description">>
): Promise<Notebook> {
  return publicApiClient.request("updateNotebook", {
    pathParams: { subject_id: notebookId },
    body: {
      name: payload.name?.trim() || undefined,
      icon: payload.icon?.trim() || undefined,
      description: payload.description?.trim() || undefined
    }
  }).then(normalizeNotebookWire);
}

/**
 * @deprecated Admin-gated legacy public mutation. Ordinary mini-program UI must not call this wrapper.
 */
export function deleteNotebook(notebookId: string) {
  return publicApiClient.request("deleteNotebook", {
    pathParams: { subject_id: notebookId }
  });
}

export async function fetchNotebookKnowledgeStatus(notebookId: string): Promise<NotebookKnowledgeStatus> {
  const payload = await publicApiClient.request("notebookKnowledgeStatus", {
    pathParams: { subject_id: notebookId }
  });
  const docCount = toApiCount(payload.doc_count);
  return {
    notebookId: payload.subject_id || notebookId,
    collection_name: payload.collection_name || "",
    doc_count: docCount,
    shared_doc_count:
      typeof payload.shared_doc_count === "number"
        ? toApiCount(payload.shared_doc_count)
        : docCount,
    personal_doc_count: toApiCount(payload.personal_doc_count),
    chapter_count: toApiCount(payload.chapter_count),
    exam_pattern_count: toApiCount(payload.exam_pattern_count),
    question_count: toApiCount(payload.question_count),
    url_count: toApiCount(payload.url_count),
    pdf_count: toApiCount(payload.pdf_count),
    personal_pdf_count: toApiCount(payload.personal_pdf_count),
    personal_url_count: toApiCount(payload.personal_url_count),
    personal_ready: toApiBoolean(payload.personal_ready),
    embedding_ready: toApiBoolean(payload.embedding_ready),
    coverage_score: toApiCount(payload.coverage_score),
    coverage_level:
      payload.coverage_level ||
      (docCount > 0
        ? NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.SPARSE
        : NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.EMPTY),
    missing_doc_types: toStringList(payload.missing_doc_types),
    suggested_actions: toStringList(payload.suggested_actions),
    retrieval_ready:
      optionalApiBoolean(payload.retrieval_ready) ??
      (toApiBoolean(payload.embedding_ready) && docCount > 0)
  };
}

export async function ingestNotebookUrls(notebookId: string, urls: string[]): Promise<NotebookUrlIngestResult> {
  const normalizedUrls = urls.map((item) => item.trim()).filter(Boolean);
  const payload = await publicApiClient.request("uploadUrls", {
    body: {
      subject_id: notebookId,
      urls: normalizedUrls
    }
  });
  return {
    total_urls: toApiCount(payload.total_urls),
    successful_urls: toApiCount(payload.successful_urls),
    total_chunks: toApiCount(payload.total_chunks),
    notebookId: payload.subject_id || notebookId,
    message: payload.message || "资料已提交"
  };
}

export async function uploadNotebookFile(
  notebookId: string,
  filePath: string,
  fileName?: string,
  allowRefresh = true
): Promise<NotebookFileUploadResult> {
  if (!API_BASE) {
    throw new Error("文件上传需要配置 TARO_APP_API_BASE 指向 Java gateway");
  }
  if (!filePath.trim()) {
    throw new Error("请选择要上传的文件");
  }

  const uploadRequest = buildPublicApiRequest("uploadPdf", {
    body: { file: fileName?.trim() || filePath, subject_id: notebookId }
  });
  const response = await Taro.uploadFile({
    url: `${API_BASE.replace(/\/$/, "")}${uploadRequest.path}`,
    filePath,
    name: "file",
    fileName: fileName?.trim() || undefined,
    formData: { subject_id: notebookId },
    header: buildUploadHeaders()
  });

  if (response.statusCode === 401 && allowRefresh) {
    const refreshed = await refreshAuthSession();
    if (refreshed) {
      return uploadNotebookFile(notebookId, filePath, fileName, false);
    }
    clearAuthSession();
    Taro.reLaunch({ url: "/pages/login/index" });
    throw new Error("登录已过期，请重新登录");
  }

  const payload = parseUploadData(response.data);
  if (!(uploadRequest.successStatuses as readonly number[]).includes(response.statusCode)) {
    throw new Error(formatApiError(
      payload,
      response.statusCode,
      `Unexpected response status ${response.statusCode} for ${uploadRequest.path}; expected ${uploadRequest.successStatuses.join(", ")}`
    ));
  }

  return {
    filename: payload.filename || fileName,
    total_pages: toApiCount(payload.total_pages),
    indexed_count: toApiCount(payload.indexed_count),
    total_chunks: toApiCount(payload.total_chunks ?? payload.indexed_count),
    notebookId: payload.subject_id || notebookId,
    message: payload.message || "资料已提交"
  };
}

export function fetchUserMemory(userId: string): Promise<Memory> {
  return publicApiClient.request("userMemory", { pathParams: { user_id: userId } }).then(normalizeMemoryPayload);
}

export function fetchKnowledgeMastery(
  userId: string,
  notebookId = DEFAULT_NOTEBOOK_ID,
  limit?: number
): Promise<KnowledgeMasteryPayload> {
  return publicApiClient.request("knowledgeMastery", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId, limit }
  })
    .then((payload) => ({
      user_id: payload.user_id,
      subject_id: payload.subject_id,
      items: Array.isArray(payload.items) ? (payload.items as KnowledgeMasteryPayload["items"]) : []
    }));
}

export function fetchLearningCenter(userId: string, notebookId?: string): Promise<LearningCenterResponse> {
  return publicApiClient.request("learningCenter", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId }
  }) as Promise<LearningCenterResponse>;
}

export function fetchLatestQuizBundle(userId: string, notebookId = DEFAULT_NOTEBOOK_ID): Promise<LatestQuizPayload> {
  return publicApiClient.request("latestQuiz", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId }
  }).then((payload) => ({
    session_id: payload.session_id,
    subject_id: payload.subject_id,
    quiz_items: normalizeQuizItems(payload.quiz_items)
  }));
}

export function fetchPracticeRecommendations(
  userId: string,
  notebookId = DEFAULT_NOTEBOOK_ID,
  limit?: number
): Promise<PracticeRecommendationPayload> {
  return publicApiClient.request("practiceRecommendations", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId, limit }
  })
    .then((payload) => ({
      subject_id: payload.subject_id,
      items: normalizeQuizItems(payload.items)
    }));
}

export function submitPracticeAttempt(payload: {
  userId: string;
  sessionId: string;
  notebookId: string;
  quizItem: QuizItem;
  selectedOption: string;
  clientRequestId?: string;
}): Promise<PracticeAttemptResult> {
  return publicApiClient.request("submitPracticeAttempt", {
    body: {
      user_id: payload.userId,
      session_id: payload.sessionId,
      subject_id: payload.notebookId,
      quiz_item: payload.quizItem as unknown as Record<string, unknown>,
      selected_option: payload.selectedOption as OptionKey,
      client_request_id: payload.clientRequestId
    }
  }).then(normalizePracticeAttemptResult);
}

export function createPracticePack(payload: PracticePackPayload): Promise<PracticePackResponse> {
  return publicApiClient.request("createPracticePack", {
    body: {
      user_id: payload.user_id,
      session_id: payload.session_id || "",
      subject_id: payload.subject_id || DEFAULT_NOTEBOOK_ID,
      request_text: payload.request_text,
      current_practice_question: (payload.current_practice_question || null) as unknown as Record<string, unknown> | null,
      last_practice_pack: (payload.last_practice_pack || []) as unknown as Record<string, unknown>[],
      context: payload.context || {}
    }
  }).then(normalizePracticePackResponse);
}

export function fetchUserProfile(userId: string): Promise<UserProfile> {
  return publicApiClient.request("getUserProfile", { pathParams: { user_id: userId } });
}

export function updateUserProfile(
  userId: string,
  payload: Partial<Pick<UserProfile, "display_name" | "agent_style_name" | "agent_style_prompt" | "onboarding_completed">>
): Promise<UserProfile> {
  return publicApiClient.request("updateUserProfile", {
    pathParams: { user_id: userId },
    body: payload
  });
}

export function logoutWechatMini(refreshToken: string) {
  return publicApiNoRefreshClient.request("wechatMiniLogout", {
    body: { refresh_token: refreshToken }
  });
}

export async function fetchSessions(userId: string): Promise<ChatSession[]> {
  const sessions = await publicApiClient.request("listSessions", { pathParams: { user_id: userId } });
  return sessions.map((session) => ({
    id: session.id,
    title: session.title,
    notebookId: session.subject_id,
    updatedAt: Date.parse(session.updated_at || "") || Date.now(),
    messageCount: Array.isArray(session.messages) ? session.messages.length : 0
  }));
}

export function deleteSession(userId: string, sessionId: string) {
  return publicApiClient.request("deleteSession", {
    pathParams: { user_id: userId, session_id: sessionId }
  });
}

export function normalizeModelConfig(config: ModelConfig): ModelConfig {
  if (toApiBoolean(config.model_switching_enabled)) {
    return {
      ...config,
      model_switching_enabled: true
    };
  }

  const lockedModelId = config.locked_model || config.current_model;
  const lockedModel =
    config.available_models.find((item) => item.id === lockedModelId) ||
    config.available_models.find((item) => item.id === config.current_model) || {
      id: lockedModelId,
      label: lockedModelId,
      provider: "OpenAI",
      family: "GPT"
    };

  return {
    ...config,
    current_model: lockedModel.id,
    available_models: [lockedModel],
    model_switching_enabled: false,
    model_switching_status: config.model_switching_status || MODEL_SWITCHING_STATUSES.DEVELOPMENT,
    locked_model: lockedModel.id
  };
}

export function fetchModelConfig(): Promise<ModelConfig> {
  return publicApiClient.request("getModelSettings").then(normalizeModelConfig);
}

/**
 * @deprecated Admin-gated legacy public mutation. Ordinary mini-program UI must not call this wrapper.
 */
export function updateModelConfig(chatModel: string): Promise<ModelConfig> {
  return publicApiClient.request("updateModelSettings", {
    body: { chat_model: chatModel }
  }).then(normalizeModelConfig);
}

export function fetchModelHealth(chatModel?: string): Promise<ModelHealth> {
  return publicApiClient.request("modelHealth", {
    query: { chat_model: chatModel }
  }).then((health) => ({
    ...health,
    chat_model_ok: toApiBoolean(health.chat_model_ok),
    model_switching_enabled:
      optionalApiBoolean(health.model_switching_enabled) ??
      health.model_switching_enabled,
    supports_tool_calling:
      optionalApiBoolean(health.supports_tool_calling) ??
      health.supports_tool_calling,
    supports_structured_output:
      optionalApiBoolean(health.supports_structured_output) ??
      health.supports_structured_output
  }));
}

export function fetchLangSmithHealth(): Promise<LangSmithHealth> {
  return publicApiClient.request("langsmithHealth");
}

export { API_BASE };
