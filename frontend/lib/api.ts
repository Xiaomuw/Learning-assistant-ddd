/**
 * 后端 API 封装
 * ==============
 * 统一管理所有后端接口调用，包括 SSE 流式请求。
 */

import {
  CHAT_JOB_RESPONSE_STATUSES,
  CHAT_RESPONSE_STATUSES,
  KNOWLEDGE_MASTERY_LEVELS,
  MODEL_SWITCHING_STATUSES,
  NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS,
  PRACTICE_ATTEMPT_ANALYSIS_STATUSES,
  buildPublicApiRequest,
  buildPublicApiPath,
  createPublicApiClient,
  type KnowledgeMasteryLevelValue,
  type LearningCenterExamFrequencyValue,
  type LearningCenterFactSourceValue,
  type LearningCenterImportanceLevelValue,
  type LearningCenterNextMoveActionValue,
  type LearningCenterNextMoveRecommendedActionValue,
  type LearningCenterStatusValue,
  type LearningCenterTestStatusValue,
  type LangSmithHealthStatusValue,
  type ModelSwitchingStatusValue,
  type NotebookKnowledgeCoverageLevelValue,
  type PracticeAttemptAnalysisStatusValue,
  type PracticeGenerationStatusValue,
  type PublicApiErrorBody,
  type PublicApiOperationId,
  type QuizDifficultyValue,
  type QuizOptionKeyValue,
  type QuizQuestionTypeValue,
  type QuizRequestActionValue,
  type QuizRequestIntentValue,
  type QuizRequestSourceValue,
  type QuizTargetModuleValue,
  type SourcePolicyValue,
  type UserStatusValue,
} from "../../contracts/generated/typescript/runtime";
import type {
  MasteryEvaluationResult as ContractMasteryEvaluationResult,
  MasteryScoreBreakdown as ContractMasteryScoreBreakdown,
  SessionMemory as ContractSessionMemory,
} from "../../contracts/generated/typescript/contracts";

// ============================================================
// 类型定义
// ============================================================

export const DEFAULT_NOTEBOOK_ID = "data-structure";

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

/** 结构化讲解 */
export interface Explanation {
  topic: string;
  thinking: string;
  steps: string[];
  mistakes: string;
  similar: string[];
}

/** 练习题 */
export type OptionKey = QuizOptionKeyValue;

export interface QuizOption {
  key: OptionKey;
  text: string;
}

export interface QuizItem {
  difficulty: string;
  question: string;
  options: QuizOption[];
  correct_option: OptionKey;
  explanation: string;
  option_rationales: Record<string, string>;
  knowledge_point: string;
  source_type: string;
  source_name: string;
  source_year?: number | null;
  question_id: string;
  hint?: string;
  subject_id?: string;
  notebook_id?: string;
  chapter_id?: string;
  topic_id?: string;
  concept_id?: string;
  concept_name?: string;
  source_session_id?: string;
}

export interface PracticeRecommendationPayload {
  notebookId: string;
  items: QuizItem[];
}

export type MasteryScoreBreakdown = ContractMasteryScoreBreakdown;
export type MasteryEvaluationResult = ContractMasteryEvaluationResult;
export type PracticeAttemptSessionMemory = ContractSessionMemory;

export interface PracticeAttemptResult {
  is_correct: boolean;
  selected_option?: OptionKey;
  correct_option: OptionKey;
  explanation: string;
  option_rationales: Record<string, string>;
  memory: Memory;
  session_memory?: PracticeAttemptSessionMemory | null;
  mastery_evaluation?: MasteryEvaluationResult | null;
  personalized_feedback?: string;
  analysis_status: PracticeAttemptAnalysisStatusValue;
}

export interface QuizRecommendedOption {
  label: string;
  value: string;
  source: QuizRequestSourceValue | "default" | "current_context";
}

export type QuizRequestAction = QuizRequestActionValue;
export type QuizRequestIntent = QuizRequestIntentValue;
export type QuizRequestSource = QuizRequestSourceValue;
export type QuizQuestionType = QuizQuestionTypeValue;
export type QuizDifficulty = QuizDifficultyValue;
export type QuizTargetModule = QuizTargetModuleValue;

export interface QuizRequestResolution {
  is_quiz_request: boolean;
  action: QuizRequestAction;
  intent: QuizRequestIntent;
  topic: string | null;
  subject_id?: string | null;
  requested_topic?: string | null;
  previous_topic?: string | null;
  active_topic?: string | null;
  should_switch_topic?: boolean;
  topic_resolution_reason?: string;
  source: QuizRequestSource;
  question_type: QuizQuestionType;
  difficulty: QuizDifficulty;
  count: number | null;
  target_module: QuizTargetModule;
  need_clarification: boolean;
  clarification_reason: string | null;
  recommended_options: QuizRecommendedOption[];
  custom_input_placeholder: string | null;
  reason: string;
}

export interface QuizClarificationPanel {
  title: string;
  description: string;
  recommended_options: QuizRecommendedOption[];
  question_type_options: QuizRecommendedOption[];
  difficulty_options: QuizRecommendedOption[];
  count_options: QuizRecommendedOption[];
  custom_input_placeholder: string;
}

export interface PracticeGenerationStatusPayload {
  [key: string]: unknown;
  status?: PracticeGenerationStatusValue;
  runtime?: string;
  source?: string;
  model_name?: string;
  generated_count?: number;
  persisted_count?: number;
  requested_count?: number;
  retry_count?: number;
  quality_passed?: boolean;
  needs_clarification?: boolean;
  empty_generation?: boolean;
  ai_generation_failed?: boolean;
  fallback_count?: number;
  partial?: boolean;
  degraded_reason?: string;
  ai_task_id?: string;
  conversation_job_id?: string;
}

export interface PracticePackResponsePayload {
  subject_id: string;
  quiz_request: QuizRequestResolution;
  quiz_clarification?: QuizClarificationPanel | null;
  items: QuizItem[];
  generation_status?: PracticeGenerationStatusPayload;
  errors?: Array<Record<string, unknown>>;
  message?: string;
}

/** 学习记忆 */
export interface Memory {
  weak_points: string[];
  error_count: Record<string, number>;
  recent_topics: string[];
  last_session?: string;
}

export interface KnowledgeMastery {
  user_id: string;
  subject_id: string;
  knowledge_point: string;
  exposure_count: number;
  attempt_count: number;
  correct_count: number;
  wrong_count: number;
  mastery_score: number;
  mastery_level: KnowledgeMasteryLevelValue;
  last_seen_at: string;
  last_practiced_at: string;
  updated_at: string;
}

export type LearningCenterStatus = LearningCenterStatusValue;
export type LearningCenterImportance = LearningCenterImportanceLevelValue;
export type LearningCenterExamFrequency = LearningCenterExamFrequencyValue;
export type LearningCenterTestStatus = LearningCenterTestStatusValue;
export type LearningCenterNextMoveAction = LearningCenterNextMoveActionValue;
export type LearningCenterNextMoveRecommendedAction = LearningCenterNextMoveRecommendedActionValue;

export interface LearningCenterStatusCounts {
  unstarted: number;
  weak: number;
  learning: number;
  mastered: number;
}

export interface LearningCenterConcept {
  concept_id: string;
  concept_name: string;
  aliases: string[];
  importance: LearningCenterImportance;
  exam_frequency: LearningCenterExamFrequency;
  prerequisites: string[];
  p_mastery: number;
  status: LearningCenterStatus;
  tested: boolean;
  test_status: LearningCenterTestStatus;
  attempt_count: number;
  correct_count: number;
  wrong_count: number;
  question_count: number;
  last_practiced_at?: string | null;
  updated_at?: string | null;
}

export interface LearningCenterTopic {
  topic_id: string;
  topic_name: string;
  mastery_score: number;
  coverage_ratio: number;
  status_counts: LearningCenterStatusCounts;
  weak_count: number;
  tested_count: number;
  untested_count: number;
  tested_ratio: number;
  attempt_count: number;
  correct_count: number;
  wrong_count: number;
  updated_at?: string | null;
  concepts: LearningCenterConcept[];
}

export interface LearningCenterChapter {
  chapter_id: string;
  chapter_name: string;
  mastery_score: number;
  coverage_ratio: number;
  status_counts: LearningCenterStatusCounts;
  weak_count: number;
  tested_count: number;
  untested_count: number;
  tested_ratio: number;
  attempt_count: number;
  correct_count: number;
  wrong_count: number;
  updated_at?: string | null;
  topics: LearningCenterTopic[];
}

export interface LearningCenterSubject {
  subject_id: string;
  subject_name: string;
  mastery_score: number;
  coverage_ratio: number;
  status_counts: LearningCenterStatusCounts;
  weak_count: number;
  tested_count: number;
  untested_count: number;
  tested_ratio: number;
  attempt_count: number;
  correct_count: number;
  wrong_count: number;
  updated_at?: string | null;
  chapters: LearningCenterChapter[];
}

export interface LearningCenterNextMove {
  subject_id: string;
  subject_name?: string | null;
  chapter_id?: string | null;
  chapter_name?: string | null;
  topic_id?: string | null;
  topic_name?: string | null;
  concept_id: string;
  concept_name: string;
  action: LearningCenterNextMoveAction;
  reason: string;
  status?: LearningCenterStatus | null;
  p_mastery?: number | null;
  recommended_action?: LearningCenterNextMoveRecommendedAction | null;
}

export interface LearningCenterResponse {
  user_id: string;
  subject_id?: string | null;
  subjects: LearningCenterSubject[];
  next_move?: LearningCenterNextMove | null;
  facts_source?: LearningCenterFactSourceValue;
  generated_at?: string | null;
}

export function normalizeMemoryPayload(value: unknown): Memory {
  const payload =
    value && typeof value === "object"
      ? (value as Partial<Memory>)
      : {};

  const errorCount =
    payload.error_count && typeof payload.error_count === "object"
      ? Object.fromEntries(
          Object.entries(payload.error_count).map(([key, count]) => [
            key,
            typeof count === "number" && Number.isFinite(count) ? count : 0,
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
    last_session:
      typeof payload.last_session === "string" ? payload.last_session : "",
  };
}

function normalizeRegisterCodeResponse(value: unknown): RegisterCodeResponse {
  const payload =
    value && typeof value === "object"
      ? (value as Partial<RegisterCodeResponse> & { retry_after_seconds?: unknown })
      : {};
  const resendAfter =
    typeof payload.resend_after_seconds === "number"
      ? payload.resend_after_seconds
      : typeof payload.retry_after_seconds === "number"
        ? payload.retry_after_seconds
        : 0;
  return {
    message: typeof payload.message === "string" ? payload.message : "",
    expires_in_seconds:
      typeof payload.expires_in_seconds === "number" ? payload.expires_in_seconds : 0,
    resend_after_seconds: resendAfter,
  };
}

function normalizeQuizItems(value: unknown): QuizItem[] {
  return Array.isArray(value) ? (value as QuizItem[]) : [];
}

function normalizeStringRecord(value: unknown): Record<string, string> {
  if (!value || typeof value !== "object") {
    return {};
  }
  return Object.fromEntries(
    Object.entries(value as Record<string, unknown>).map(([key, item]) => [
      key,
      typeof item === "string" ? item : String(item ?? ""),
    ])
  );
}

function normalizeOptionKey(value: unknown, fallback: QuizOption["key"] = "A"): QuizOption["key"] {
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
  "issues",
];

const PRACTICE_ATTEMPT_ANALYSIS_STATUS_VALUES = new Set<string>(
  Object.values(PRACTICE_ATTEMPT_ANALYSIS_STATUSES)
);

function normalizePracticeAttemptAnalysisStatus(value: unknown): PracticeAttemptAnalysisStatusValue {
  return typeof value === "string" && PRACTICE_ATTEMPT_ANALYSIS_STATUS_VALUES.has(value)
    ? (value as PracticeAttemptAnalysisStatusValue)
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

function normalizeMasteryEvaluationResult(value: unknown): MasteryEvaluationResult | null {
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
  return value as MasteryEvaluationResult;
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
        ? (payload.session_memory as PracticeAttemptSessionMemory)
        : null,
    mastery_evaluation: normalizeMasteryEvaluationResult(payload.mastery_evaluation),
    personalized_feedback:
      typeof payload.personalized_feedback === "string"
        ? payload.personalized_feedback
        : undefined,
    analysis_status: normalizePracticeAttemptAnalysisStatus(payload.analysis_status),
  };
}

function normalizePracticePackResponse(value: unknown): PracticePackResponsePayload {
  const payload =
    value && typeof value === "object"
      ? (value as Record<string, unknown>)
      : {};
  return {
    subject_id: typeof payload.subject_id === "string" ? payload.subject_id : DEFAULT_NOTEBOOK_ID,
    quiz_request: payload.quiz_request as QuizRequestResolution,
    quiz_clarification:
      payload.quiz_clarification && typeof payload.quiz_clarification === "object"
        ? (payload.quiz_clarification as QuizClarificationPanel)
        : null,
    items: normalizeQuizItems(payload.items),
    generation_status:
      payload.generation_status && typeof payload.generation_status === "object"
        ? (payload.generation_status as PracticeGenerationStatusPayload)
        : undefined,
    errors: Array.isArray(payload.errors)
      ? (payload.errors as Array<Record<string, unknown>>)
      : undefined,
    message: typeof payload.message === "string" ? payload.message : undefined,
  };
}

/** 会话摘要（中期记忆） */
export interface SessionMemory {
  summaryText: string;
  activeTopic: string;
  currentGoal: string;
  openLoops: string[];
  resolvedPoints: string[];
  lastQuestionType: string;
  lastUpdatedAt: string;
}

export interface MessageProcessStage {
  key: string;
  label: string;
  status: "running" | "completed" | "failed";
  detail: string;
  elapsed?: number;
}

export interface MessageProcessExecution {
  mode?: string;
  degraded?: boolean;
  modelId?: string;
  modelFamily?: string;
  modelProvider?: string;
  primaryModelId?: string;
  fallbackModelId?: string;
  fallbackUsed?: boolean;
  fallbackReason?: string;
  modelAttempts?: Array<{
    model_id?: string;
    modelId?: string;
    role?: "primary" | "fallback" | string;
    status?: "ok" | "failed" | string;
    reason?: string;
  }>;
  streamingMode?: "node" | "token" | "none" | string;
  modelLatencyMs?: number;
}

export interface MessageProcessToolCall {
  name: string;
  label: string;
  success: boolean;
  argsSummary: string;
  error?: string;
  docCount?: number;
}

export interface MessageProcess {
  currentStage: string;
  stages: MessageProcessStage[];
  reasoningSummary?: string;
  reasoningTrace?: string;
  reasoningTraceEphemeral?: true;
  execution?: MessageProcessExecution;
  toolCalls?: MessageProcessToolCall[];
}

/** 聊天消息 */
export interface Message {
  role: "user" | "assistant";
  content: string;
  timestamp: number;
  explanation?: Explanation;
  quiz?: QuizItem[];
  quizRequest?: QuizRequestResolution;
  quizClarification?: QuizClarificationPanel;
  process?: MessageProcess;
  questionType?: string;  // 路由分类结果，用于 ExplanationCard 差异化渲染
  route?: string;         // 执行路线 fast / explain / rag / agent
}

/** 聊天会话 */
export interface ChatSession {
  id: string;
  title: string;
  notebookId: string;
  updatedAt: number;
  messages: Message[];
  sessionMemory?: SessionMemory;
  latestQuiz?: QuizItem[];
}

/** SSE 事件 */
export interface SSEEvent {
  event: string;
  data: unknown;
}

export interface SendChatOptions {
  notebookId?: string;
  sessionId?: string;
  thinkingMode?: boolean;
  allowWeb?: boolean;
  sourcePolicy?: SourcePolicyValue;
  clientRequestId?: string;
  idleTimeoutMs?: number;
  maxConnectRetries?: number;
  onRetry?: (attempt: number, maxRetries: number) => void;
}

const CHAT_CONNECT_RETRY_STATUS = new Set([502, 503, 504]);
const CHAT_JOB_DEFAULT_RETRY_AFTER_MS = 2000;
const CHAT_JOB_MAX_RETRY_AFTER_MS = 10000;
const CHAT_JOB_MAX_POLL_MS = 90000;

class ChatConnectionError extends Error {
  attempts: number;
  retryable: boolean;
  status?: number;
  statusCode?: number;
  status_code?: number;
  receivedAnyEvent: boolean;
  reason?: string;
  jobId?: string;
  job_id?: string;
  requestId?: string;
  request_id?: string;
  retryAfterMs?: number;
  retry_after_ms?: number;

  constructor(
    message: string,
    {
      attempts,
      retryable,
      status,
      receivedAnyEvent = false,
      reason,
      jobId,
      requestId,
      retryAfterMs,
    }: {
      attempts: number;
      retryable: boolean;
      status?: number;
      receivedAnyEvent?: boolean;
      reason?: string;
      jobId?: string;
      requestId?: string;
      retryAfterMs?: number;
    },
  ) {
    super(message);
    this.name = "ChatConnectionError";
    this.attempts = attempts;
    this.retryable = retryable;
    this.status = status;
    this.statusCode = status;
    this.status_code = status;
    this.receivedAnyEvent = receivedAnyEvent;
    this.reason = reason;
    this.jobId = jobId;
    this.job_id = jobId;
    this.requestId = requestId;
    this.request_id = requestId;
    this.retryAfterMs = retryAfterMs;
    this.retry_after_ms = retryAfterMs;
  }
}

/** 笔记本 */
export interface Notebook {
  id: string;
  name: string;
  icon: string;
  description: string;
  doc_count: number;
  created_at: string;
}

export interface NotebookKnowledgeStatus {
  notebookId: string;
  collection_name: string;
  doc_count: number;
  shared_doc_count: number;
  personal_doc_count: number;
  chapter_count: number;
  exam_pattern_count: number;
  question_count: number;
  url_count: number;
  pdf_count: number;
  personal_pdf_count: number;
  personal_url_count: number;
  personal_ready: boolean;
  embedding_ready: boolean;
  coverage_score: number;
  coverage_level: NotebookKnowledgeCoverageLevelValue;
  missing_doc_types: string[];
  suggested_actions: string[];
  retrieval_ready: boolean;
}

interface NotebookKnowledgeStatusWire {
  subject_id: string;
  collection_name: string;
  doc_count: number;
  shared_doc_count?: number;
  personal_doc_count?: number;
  chapter_count: number;
  exam_pattern_count?: number;
  question_count: number;
  url_count: number;
  pdf_count: number;
  personal_pdf_count?: number;
  personal_url_count?: number;
  personal_ready?: boolean;
  embedding_ready: boolean;
  coverage_score?: number;
  coverage_level?: NotebookKnowledgeCoverageLevelValue;
  missing_doc_types?: string[];
  suggested_actions?: string[];
  retrieval_ready?: boolean;
}

/**
 * @deprecated 保留一轮兼容，前端页面和组件应统一使用 Notebook 语义。
 */
export type Subject = Notebook;

export interface NotebookUploadResult extends UploadResult {
  notebookId: string;
}

export interface NotebookUrlIngestResult {
  total_urls: number;
  successful_urls: number;
  total_chunks: number;
  notebookId: string;
  message: string;
}

interface NotebookUploadWireResult extends UploadResult {
  subject_id?: string;
}

interface NotebookUrlIngestWireResult {
  total_urls: number;
  successful_urls: number;
  total_chunks: number;
  subject_id?: string;
  message: string;
}

/** 可选聊天模型 */
export interface SelectableModel {
  id: string;
  label: string;
  provider: string;
  family: string;
}

export type ModelSwitchingStatus = ModelSwitchingStatusValue;

/** 模型配置 */
export interface ModelConfig {
  current_model: string;
  embedding_model: string;
  available_models: SelectableModel[];
  model_switching_enabled?: boolean;
  model_switching_status?: ModelSwitchingStatus;
  locked_model?: string;
}

export interface ModelHealth {
  chat_model: string;
  chat_model_ok: boolean;
  chat_model_error?: string | null;
  model_switching_enabled?: boolean;
  model_switching_status?: ModelSwitchingStatus;
  supports_tool_calling?: boolean;
  supports_structured_output?: boolean;
}

export interface LangSmithHealth {
  status: LangSmithHealthStatusValue;
  enabled: boolean;
  project: string;
  endpoint: string;
  has_api_key: boolean;
  sdk_available: boolean;
  client_ready: boolean;
  langchain_tracing_v2: boolean;
  langchain_project: string;
  langchain_endpoint: string;
  host?: string | null;
  error_type?: string | null;
}

/** 用户级 Agent 风格设置 */
export interface UserProfile {
  user_id: string;
  display_name: string;
  agent_style_name: string;
  agent_style_prompt: string;
  onboarding_completed: boolean;
}

export interface AuthUser {
  id: string;
  email: string;
  display_name: string;
  status: UserStatusValue;
}

interface AuthEnvelope {
  user: AuthUser;
}

export interface RegisterCodeResponse {
  message: string;
  expires_in_seconds: number;
  resend_after_seconds: number;
}

export type AdminUserAccountStatus = "active" | "disabled";

export interface AdminUserSummary {
  id: string;
  email: string;
  display_name?: string;
  status: AdminUserAccountStatus;
}

export interface AdminMeResponse {
  user: AdminUserSummary;
  role: string;
  permissions: string[];
}

export interface AdminResourceSummary {
  total: number;
  by_status: Record<string, number>;
}

export interface AdminDashboardResponse {
  generated_at: string;
  users: AdminResourceSummary;
  notebooks: AdminResourceSummary;
  chat_async_jobs: AdminResourceSummary;
  graph_runs: AdminResourceSummary;
  node_runs: AdminResourceSummary;
  tool_runs: AdminResourceSummary;
}

export interface AdminAuditLogRecord {
  id: string;
  actor_user_id: string;
  action: string;
  target_type: string;
  target_id: string;
  payload: Record<string, unknown>;
  created_at: string;
}

export interface AdminAuditLogListResponse {
  total: number;
  logs: AdminAuditLogRecord[];
}

export interface AdminUserListItem extends AdminUserSummary {
  created_at?: string;
  updated_at?: string;
  last_login_at?: string | null;
  is_admin?: boolean;
  admin_role?: string;
}

export interface AdminUserListResponse {
  total: number;
  limit?: number;
  offset?: number;
  users: AdminUserListItem[];
}

export interface AdminUserProfileSummary {
  display_name?: string;
  agent_style_name?: string;
  onboarding_completed?: boolean;
}

export interface AdminUserDetailResponse {
  user: AdminUserListItem;
  profile: AdminUserProfileSummary;
  active_refresh_token_count: number;
  chat_session_count: number;
  chat_async_jobs: AdminResourceSummary;
}

export interface AdminNotebookKnowledgeStatus {
  subject_id: string;
  name?: string;
  icon?: string;
  description?: string;
  created_at?: string;
  collection_name?: string;
  doc_count?: number;
  shared_doc_count?: number;
  personal_doc_count?: number;
  chapter_count?: number;
  exam_pattern_count?: number;
  question_count?: number;
  url_count?: number;
  pdf_count?: number;
  personal_pdf_count?: number;
  personal_url_count?: number;
  personal_ready?: boolean;
  pgvector_ready?: boolean;
  embedding_ready?: boolean;
  embedding_model_ready?: boolean;
  embedding_model_error?: string;
  schema_ready?: boolean;
  index_ready?: boolean;
  schema_issues?: string[];
  content_ready?: boolean;
  coverage_score?: number;
  coverage_level?: string;
  missing_doc_types?: string[];
  suggested_actions?: string[];
  retrieval_ready?: boolean;
}

export interface AdminNotebookStatusListResponse {
  total: number;
  notebooks: AdminNotebookKnowledgeStatus[];
}

export interface AdminNotebookMutationResponse {
  subject_id: string;
  name: string;
  icon?: string;
  description?: string;
  message?: string;
}

export interface AdminNotebookDeleteResponse {
  subject_id: string;
  deleted: boolean;
  message?: string;
}

export interface AdminNotebookKnowledgeGenerateResponse {
  subject_id: string;
  subject_name: string;
  chapters?: number;
  total_chunks?: number;
  chapter_titles?: string[];
  message?: string;
}

export interface AdminChatAsyncJobListItem {
  job_id: string;
  user_id?: string;
  session_id?: string;
  conversation_id?: string;
  client_request_id?: string | null;
  request_id?: string;
  trace_id?: string;
  status: string;
  route?: string;
  created_at?: string;
  updated_at?: string;
  expires_at?: string | null;
  has_request_payload?: boolean;
  has_result?: boolean;
  has_error?: boolean;
  has_response_payload?: boolean;
  error_code?: string | null;
  error_message?: string | null;
  final_answer_chars?: number;
}

export interface AdminChatAsyncJobListResponse {
  total: number;
  limit?: number;
  offset?: number;
  jobs: AdminChatAsyncJobListItem[];
}

export interface AdminChatAsyncJobDetailResponse {
  job: AdminChatAsyncJobListItem;
  request_payload_keys: string[];
  result_keys: string[];
  error_keys: string[];
}

export interface AdminGraphRunListItem {
  id: string;
  graph_type?: string;
  graph_version?: string;
  run_name?: string;
  status: string;
  user_id?: string;
  session_id?: string;
  thread_id?: string;
  subject_id?: string;
  notebook_id?: string;
  source_policy?: string;
  request_mode?: string;
  has_langsmith_run?: boolean;
  sampled?: boolean;
  has_metadata?: boolean;
  has_inputs_summary?: boolean;
  has_outputs_summary?: boolean;
  error_type?: string;
  node_run_count?: number;
  tool_run_count?: number;
  started_at?: string;
  created_at?: string;
  ended_at?: string | null;
  latency_ms?: number | null;
}

export interface AdminGraphRunListResponse {
  total: number;
  limit?: number;
  offset?: number;
  graph_runs: AdminGraphRunListItem[];
}

export interface AdminGraphRunDetailResponse {
  graph_run: AdminGraphRunListItem;
  metadata_keys: string[];
  inputs_summary_keys: string[];
  outputs_summary_keys: string[];
}

export interface AdminNodeRunListItem {
  id: string;
  graph_run_id?: string;
  node_name?: string;
  status: string;
  has_input_summary?: boolean;
  has_output_summary?: boolean;
  error_type?: string;
  latency_ms?: number;
  started_at?: string;
  ended_at?: string;
}

export interface AdminNodeRunListResponse {
  total: number;
  limit?: number;
  offset?: number;
  node_runs: AdminNodeRunListItem[];
}

export interface AdminToolRunListItem {
  id: string;
  graph_run_id?: string;
  tool_id?: string;
  provider?: string;
  capability?: string;
  status: string;
  has_input_summary?: boolean;
  has_output_summary?: boolean;
  evidence_ref_count?: number;
  latency_ms?: number;
  error_type?: string;
  created_at?: string;
}

export interface AdminToolRunListResponse {
  total: number;
  limit?: number;
  offset?: number;
  tool_runs: AdminToolRunListItem[];
}

export interface AdminModelHealthResponse {
  chat_model: string;
  chat_model_ok: boolean;
  chat_model_error?: string | null;
  model_switching_enabled: boolean;
  model_switching_status: string;
  supports_tool_calling: boolean;
  supports_structured_output: boolean;
}

export interface AdminModelConfigUpdateResponse {
  current_model: string;
  model_switching_enabled: boolean;
  model_switching_status: string;
  locked_model?: string;
  message?: string;
}

export interface AdminLangSmithHealthResponse {
  status: string;
  enabled: boolean;
  project: string;
  endpoint: string;
  has_api_key: boolean;
  sdk_available: boolean;
  client_ready: boolean;
  langchain_tracing_v2: boolean;
  langchain_project?: string;
  langchain_endpoint?: string;
  host?: string | null;
  error_type?: string | null;
}

export interface AdminUserRefreshTokenRevokeResponse {
  user_id: string;
  revoked_token_count: number;
  message?: string;
}

export interface AdminChatAsyncJobRetryResponse {
  job_id: string;
  status: string;
  retry_request_id: string;
  message?: string;
}

export interface AdminNotebookRebuildResponse {
  subject_id: string;
  subject_name: string;
  rebuild_source: string;
  chapters: number;
  total_chunks: number;
  chapter_titles?: string[];
  message?: string;
}

export interface AdminMasteryReevaluationResponse {
  user_id: string;
  subject_id?: string | null;
  run_id: string;
  updated_count: number;
  snapshot_count: number;
  consumed_signal_count: number;
  warning_count: number;
  message?: string;
}

export interface AdminQuestionImportResponse {
  total: number;
  inserted: number;
  updated: number;
  skipped: number;
  message?: string;
}

export interface AdminQuestionRetireResponse {
  question_id: string;
  retired: boolean;
  message?: string;
}

// ============================================================
// 配置
// ============================================================

const API_BASE = process.env.NEXT_PUBLIC_API_BASE ?? "/api";

const publicApiPath = buildPublicApiPath;

const AUTH_REFRESH_RETRY_EXCLUDED_PREFIXES = [
  publicApiPath("login"),
  publicApiPath("legacyRegister"),
  publicApiPath("refresh"),
  publicApiPath("logout"),
];

// ============================================================
// Auth — 登录 / 注册 / 当前用户
// ============================================================

export function fetchCurrentUser(): Promise<AuthEnvelope> {
  return publicApiClient.request("me");
}

export function loginWithPassword(email: string, password: string): Promise<AuthEnvelope> {
  return publicApiNoRefreshClient.request("login", {
    body: { email, password },
  });
}

export function sendRegisterCode(email: string): Promise<RegisterCodeResponse> {
  return publicApiNoRefreshClient.request("sendRegisterCode", { body: { email } }).then(normalizeRegisterCodeResponse);
}

export function completeRegisterWithPassword(
  email: string,
  code: string,
  password: string,
  displayName?: string
): Promise<AuthEnvelope> {
  return publicApiNoRefreshClient.request("completeRegister", {
    body: {
      email,
      code,
      password,
      display_name: displayName?.trim() || undefined,
    },
  });
}

export function registerWithPassword(
  email: string,
  code: string,
  password: string,
  displayName?: string
): Promise<AuthEnvelope> {
  return completeRegisterWithPassword(email, code, password, displayName);
}

export function logoutSession(): Promise<{ message: string }> {
  return publicApiNoRefreshClient.request("logout");
}

export function changePasswordWithCurrentSession(
  currentPassword: string,
  newPassword: string
): Promise<AuthEnvelope> {
  return publicApiNoRefreshClient.request("changePassword", {
    body: {
      current_password: currentPassword,
      new_password: newPassword,
    },
  });
}

export function fetchAdminMe(): Promise<AdminMeResponse> {
  return request<AdminMeResponse>("/admin/me");
}

export function fetchAdminDashboard(): Promise<AdminDashboardResponse> {
  return request<AdminDashboardResponse>("/admin/dashboard");
}

export function fetchAdminAuditLogs(limit = 20): Promise<AdminAuditLogListResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return request<AdminAuditLogListResponse>(`/admin/audit-logs?${params.toString()}`);
}

export function fetchAdminUsers(limit = 8): Promise<AdminUserListResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return request<AdminUserListResponse>(`/admin/users?${params.toString()}`);
}

export function fetchAdminUserDetail(userId: string): Promise<AdminUserDetailResponse> {
  return request<AdminUserDetailResponse>(`/admin/users/${encodeURIComponent(userId)}`);
}

export function fetchAdminNotebooks(): Promise<AdminNotebookStatusListResponse> {
  return request<AdminNotebookStatusListResponse>("/admin/notebooks");
}

export function createAdminNotebook(payload: {
  name: string;
  icon?: string;
  description?: string;
}): Promise<AdminNotebookMutationResponse> {
  return request<AdminNotebookMutationResponse>("/admin/notebooks", {
    method: "POST",
    body: JSON.stringify({
      name: payload.name,
      icon: payload.icon ?? "📚",
      description: payload.description ?? "",
    }),
  });
}

export function updateAdminNotebook(
  subjectId: string,
  payload: { name: string; icon?: string; description?: string }
): Promise<AdminNotebookMutationResponse> {
  return request<AdminNotebookMutationResponse>(`/admin/notebooks/${encodeURIComponent(subjectId)}`, {
    method: "PUT",
    body: JSON.stringify({
      name: payload.name,
      icon: payload.icon ?? "📚",
      description: payload.description ?? "",
    }),
  });
}

export function deleteAdminNotebook(subjectId: string): Promise<AdminNotebookDeleteResponse> {
  return request<AdminNotebookDeleteResponse>(`/admin/notebooks/${encodeURIComponent(subjectId)}`, {
    method: "DELETE",
  });
}

export function fetchAdminChatAsyncJobs(limit = 8): Promise<AdminChatAsyncJobListResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return request<AdminChatAsyncJobListResponse>(`/admin/chat-async-jobs?${params.toString()}`);
}

export function fetchAdminChatAsyncJobDetail(jobId: string): Promise<AdminChatAsyncJobDetailResponse> {
  return request<AdminChatAsyncJobDetailResponse>(`/admin/chat-async-jobs/${encodeURIComponent(jobId)}`);
}

export function fetchAdminGraphRuns(limit = 8): Promise<AdminGraphRunListResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return request<AdminGraphRunListResponse>(`/admin/graph-runs?${params.toString()}`);
}

export function fetchAdminGraphRunDetail(graphRunId: string): Promise<AdminGraphRunDetailResponse> {
  return request<AdminGraphRunDetailResponse>(`/admin/graph-runs/${encodeURIComponent(graphRunId)}`);
}

export function fetchAdminNodeRuns(graphRunId: string, limit = 8): Promise<AdminNodeRunListResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return request<AdminNodeRunListResponse>(
    `/admin/graph-runs/${encodeURIComponent(graphRunId)}/node-runs?${params.toString()}`
  );
}

export function fetchAdminToolRuns(graphRunId: string, limit = 8): Promise<AdminToolRunListResponse> {
  const params = new URLSearchParams({ limit: String(limit) });
  return request<AdminToolRunListResponse>(
    `/admin/graph-runs/${encodeURIComponent(graphRunId)}/tool-runs?${params.toString()}`
  );
}

export function fetchAdminModelHealth(): Promise<AdminModelHealthResponse> {
  return request<AdminModelHealthResponse>("/admin/system/model/health");
}

export function updateAdminModelConfig(chatModel: string): Promise<AdminModelConfigUpdateResponse> {
  return request<AdminModelConfigUpdateResponse>("/admin/system/model", {
    method: "POST",
    body: JSON.stringify({ chat_model: chatModel }),
  });
}

export function fetchAdminLangSmithHealth(): Promise<AdminLangSmithHealthResponse> {
  return request<AdminLangSmithHealthResponse>("/admin/system/langsmith/health");
}

export function updateAdminUserStatus(userId: string, status: AdminUserAccountStatus): Promise<AdminUserDetailResponse> {
  return request<AdminUserDetailResponse>(`/admin/users/${encodeURIComponent(userId)}/status`, {
    method: "POST",
    body: JSON.stringify({ status }),
  });
}

export function revokeAdminRefreshTokens(userId: string): Promise<AdminUserRefreshTokenRevokeResponse> {
  return request<AdminUserRefreshTokenRevokeResponse>(
    `/admin/users/${encodeURIComponent(userId)}/refresh-tokens/revoke`,
    { method: "POST" }
  );
}

export function retryAdminChatAsyncJob(jobId: string): Promise<AdminChatAsyncJobRetryResponse> {
  return request<AdminChatAsyncJobRetryResponse>(
    `/admin/chat-async-jobs/${encodeURIComponent(jobId)}/retry`,
    { method: "POST" }
  );
}

export function rebuildAdminNotebookKnowledge(subjectId: string): Promise<AdminNotebookRebuildResponse> {
  return request<AdminNotebookRebuildResponse>(
    `/admin/notebooks/${encodeURIComponent(subjectId)}/knowledge/rebuild`,
    {
      method: "POST",
      body: JSON.stringify({ source: "builtin_seed" }),
    }
  );
}

export function generateAdminNotebookKnowledge(subjectId: string): Promise<AdminNotebookKnowledgeGenerateResponse> {
  return request<AdminNotebookKnowledgeGenerateResponse>(
    `/admin/notebooks/${encodeURIComponent(subjectId)}/knowledge/generate`,
    { method: "POST" }
  );
}

export function reEvaluateAdminMastery(
  userId: string,
  subjectId?: string | null
): Promise<AdminMasteryReevaluationResponse> {
  return request<AdminMasteryReevaluationResponse>(
    `/admin/users/${encodeURIComponent(userId)}/mastery/re-evaluate`,
    {
      method: "POST",
      body: JSON.stringify({ subject_id: subjectId || null }),
    }
  );
}

export function importAdminQuestions(
  items: Array<Record<string, unknown>>,
  options: { onConflict?: "skip" | "upsert"; sourceFile?: string } = {}
): Promise<AdminQuestionImportResponse> {
  return request<AdminQuestionImportResponse>("/admin/questions/import", {
    method: "POST",
    body: JSON.stringify({
      items,
      on_conflict: options.onConflict ?? "skip",
      source_file: options.sourceFile ?? "admin-console-inline",
    }),
  });
}

export function retireAdminQuestion(questionId: string): Promise<AdminQuestionRetireResponse> {
  return request<AdminQuestionRetireResponse>(
    `/admin/questions/${encodeURIComponent(questionId)}/retire`,
    { method: "POST" }
  );
}

// ============================================================
// 通用请求
// ============================================================

async function request<T>(
  path: string,
  options?: RequestInit,
  allowRefreshRetry = true,
  expectedStatuses?: readonly number[],
): Promise<T> {
  const res = await fetch(`${API_BASE}${path}`, {
    headers: { "Content-Type": "application/json" },
    credentials: "include",
    ...options,
  });

  if (
    res.status === 401 &&
    allowRefreshRetry &&
    !AUTH_REFRESH_RETRY_EXCLUDED_PREFIXES.some((prefix) => path.startsWith(prefix))
  ) {
    const refreshed = await refreshAuthSession();
    if (refreshed) {
      return request<T>(path, options, false, expectedStatuses);
    }
  }

  if (!isExpectedPublicApiStatus(res.status, expectedStatuses)) {
    throw new Error(await readPublicApiStatusError(res, path, expectedStatuses));
  }
  return res.json() as Promise<T>;
}

const publicApiClient = createPublicApiClient(async ({ path, method, body, successStatuses }) => {
  const init: RequestInit = { method };
  if (body !== undefined) {
    init.body = JSON.stringify(body);
  }
  return request(path, init, true, successStatuses);
});

const publicApiNoRefreshClient = createPublicApiClient(async ({ path, method, body, successStatuses }) => {
  const init: RequestInit = { method };
  if (body !== undefined) {
    init.body = JSON.stringify(body);
  }
  return request(path, init, false, successStatuses);
});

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
    icon: payload.icon ?? "📘",
    description: payload.description ?? "",
    doc_count: typeof payload.doc_count === "number" ? payload.doc_count : 0,
    created_at: payload.created_at ?? "",
  };
}

let refreshPromise: Promise<boolean> | null = null;

function formatApiErrorDetail(detail: unknown): string {
  if (typeof detail === "string" && detail.trim()) {
    return detail;
  }

  if (Array.isArray(detail)) {
    const messages = detail
      .map((item) => {
        if (typeof item === "string") {
          return item;
        }
        if (item && typeof item === "object" && "msg" in item) {
          return String((item as { msg?: unknown }).msg ?? "");
        }
        return "";
      })
      .filter(Boolean);
    if (messages.length > 0) {
      return messages.join("；");
    }
  }

  if (detail && typeof detail === "object") {
    const record = detail as Record<string, unknown>;
    if (typeof record.message === "string" && record.message.trim()) {
      return record.message;
    }
    if (typeof record.reason === "string" && record.reason.trim()) {
      return record.reason;
    }
    return JSON.stringify(detail);
  }

  return "请求失败，请稍后重试。";
}

function formatPublicApiErrorField(value: unknown): string | null {
  const message = formatApiErrorDetail(value);
  return message === "请求失败，请稍后重试。" ? null : message;
}

function formatPublicApiError(payload: PublicApiErrorPayload | null | undefined, fallback: string): string {
  for (const value of [
    payload?.detail,
    payload?.error,
    payload?.reason,
    payload?.code,
    payload?.message,
    fallback,
  ]) {
    const message = formatPublicApiErrorField(value);
    if (message) {
      return message;
    }
  }
  return "请求失败，请稍后重试。";
}

async function readErrorMessage(response: Response): Promise<string> {
  const contentType = response.headers.get("content-type") ?? "";

  if (contentType.includes("application/json")) {
    const payload = (await response.json().catch(() => null)) as PublicApiErrorPayload | null;
    const message = formatPublicApiError(payload, "");
    if (message !== "请求失败，请稍后重试。") {
      return message;
    }
    if (payload) {
      return JSON.stringify(payload);
    }
  }

  const text = await response.text().catch(() => "");
  if (text.trim()) {
    return text.trim();
  }

  return response.statusText || `请求失败（${response.status}）`;
}

function isExpectedPublicApiStatus(status: number, expectedStatuses?: readonly number[]): boolean {
  return expectedStatuses && expectedStatuses.length > 0
    ? expectedStatuses.includes(status)
    : status >= 200 && status < 300;
}

function publicApiStatusFallback(path: string, status: number, expectedStatuses?: readonly number[]): string {
  return expectedStatuses && expectedStatuses.length > 0
    ? `Unexpected response status ${status} for ${path}; expected ${expectedStatuses.join(", ")}`
    : `请求失败（${status}）`;
}

async function readPublicApiStatusError(
  response: Response,
  path: string,
  expectedStatuses?: readonly number[],
): Promise<string> {
  const fallback = publicApiStatusFallback(path, response.status, expectedStatuses);
  const contentType = response.headers.get("content-type") ?? "";

  if (contentType.includes("application/json")) {
    const payload = (await response.json().catch(() => null)) as PublicApiErrorPayload | null;
    return formatPublicApiError(payload, fallback);
  }

  const text = await response.text().catch(() => "");
  if (text.trim() && (response.status < 200 || response.status >= 300)) {
    return text.trim();
  }
  return fallback;
}

function normalizeErrorMessage(error: unknown): string {
  if (error instanceof Error && typeof error.message === "string" && error.message.trim()) {
    return error.message.trim();
  }
  if (typeof error === "string" && error.trim()) {
    return error.trim();
  }
  if (error && typeof error === "object") {
    const record = error as Record<string, unknown>;
    for (const key of ["message", "detail", "error", "reason"]) {
      const value = record[key];
      if (typeof value === "string" && value.trim()) {
        return value.trim();
      }
    }
  }
  return "连接学习引擎时出现未知错误。";
}

function buildChatConnectionFailureMessage(error: unknown, attempts: number): string {
  const message = normalizeErrorMessage(error);
  const retryText =
    attempts > 1 ? `已自动重试 ${attempts - 1} 次，仍无法连接学习引擎。` : "无法连接学习引擎。";
  return `${retryText}${message ? `原因：${message}` : ""} 请检查后端服务或稍后重试。`;
}

function buildChatStreamFailure(error: unknown, receivedAnyEvent: boolean): ChatConnectionError {
  const payload =
    error && typeof error === "object" && !Array.isArray(error)
      ? (error as Record<string, unknown>)
      : {};
  const detailPayload =
    payload.detail && typeof payload.detail === "object" && !Array.isArray(payload.detail)
      ? (payload.detail as Record<string, unknown>)
      : {};
  const reason =
    typeof payload.reason === "string" && payload.reason.trim()
      ? payload.reason
      : typeof payload.code === "string" && payload.code.trim()
        ? payload.code
        : typeof payload.error_type === "string" && payload.error_type.trim()
          ? payload.error_type
          : typeof payload.streaming_degraded_reason === "string" && payload.streaming_degraded_reason.trim()
            ? payload.streaming_degraded_reason
            : "workflow_error";
  const retryable = optionalApiBoolean(payload.retryable) ?? true;
  const status =
    typeof payload.status_code === "number"
      ? payload.status_code
      : typeof payload.statusCode === "number"
        ? payload.statusCode
        : undefined;
  const jobId =
    typeof payload.job_id === "string" && payload.job_id.trim()
      ? payload.job_id.trim()
      : typeof payload.jobId === "string" && payload.jobId.trim()
        ? payload.jobId.trim()
        : undefined;
  const requestId =
    typeof payload.request_id === "string" && payload.request_id.trim()
      ? payload.request_id.trim()
      : typeof payload.requestId === "string" && payload.requestId.trim()
        ? payload.requestId.trim()
        : undefined;
  const retryAfterMs = optionalChatRetryAfterMs(
    payload.retry_after_ms ??
      payload.retryAfterMs ??
      detailPayload.retry_after_ms ??
      detailPayload.retryAfterMs
  );
  const rawMessage = normalizeErrorMessage(error);
  let message: string;

  if (reason === "timeout") {
    message = `处理超时：学习引擎处理时间较长，本轮请求已经中断。你可以稍后重试，或换一种更具体的问法。${rawMessage ? `原因：${rawMessage}` : ""}`;
  } else if (reason === "model_unavailable") {
    message = `模型服务暂时不可用：${rawMessage} 请稍后再试。`;
  } else if (reason === "expired" || reason === "chat_job_expired") {
    message = `任务已过期：${rawMessage || "后台聊天任务已过期，请重新发送问题。"}`;
  } else if (reason === "stream_cancelled") {
    message = "连接已中断：当前回答没有完整返回，你可以直接手动重试。";
  } else {
    message = `处理失败：${rawMessage} 你可以直接手动重试。`;
  }

  return new ChatConnectionError(message, {
    attempts: 1,
    retryable,
    receivedAnyEvent,
    reason,
    status,
    jobId,
    requestId,
    retryAfterMs,
  });
}

function wait(ms: number): Promise<void> {
  return new Promise((resolve) => window.setTimeout(resolve, ms));
}

function optionalChatRetryAfterMs(value: unknown): number | undefined {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : undefined;
}

function createChatClientRequestId(): string {
  const randomUuid = typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
  return `h5-chat-${randomUuid}`;
}

function boundedChatJobRetryAfterMs(value: unknown): number {
  const parsed = Number(value);
  if (!Number.isFinite(parsed)) {
    return CHAT_JOB_DEFAULT_RETRY_AFTER_MS;
  }
  return Math.max(1000, Math.min(CHAT_JOB_MAX_RETRY_AFTER_MS, parsed));
}

async function refreshAuthSession(): Promise<boolean> {
  if (!refreshPromise) {
    refreshPromise = publicApiNoRefreshClient.request("refresh")
      .then(() => true)
      .catch(() => false)
      .finally(() => {
        refreshPromise = null;
      });
  }

  return refreshPromise;
}

// ============================================================
// Chat — SSE 流式请求
// ============================================================

/**
 * 发起 SSE 流式聊天请求
 *
 * @param userId  用户 ID
 * @param question  用户问题
 * @param onEvent  每个 SSE 事件的回调
 * @param onDone   流结束回调
 * @param onError  错误回调
 */
export function sendChatSSE(
  userId: string,
  question: string,
  onEvent: (event: SSEEvent) => void,
  onDone?: () => void,
  onError?: (error: Error) => void,
  options: SendChatOptions = {},
): AbortController {
  const controller = new AbortController();
  const idleTimeoutMs = options.idleTimeoutMs ?? 90000;
  const maxConnectRetries = Math.max(0, options.maxConnectRetries ?? 2);
  let timeoutId: ReturnType<typeof setTimeout> | null = null;
  let finished = false;
  let receivedAnyEvent = false;
  let pendingChatJob:
    | { jobId: string; retryAfterMs: number; requestId?: string }
    | null = null;

  const cleanup = () => {
    finished = true;
    if (timeoutId) {
      clearTimeout(timeoutId);
      timeoutId = null;
    }
  };

  const scheduleIdleTimeout = () => {
    if (finished || idleTimeoutMs <= 0) {
      return;
    }

    if (timeoutId) {
      clearTimeout(timeoutId);
    }

    timeoutId = setTimeout(() => {
      if (finished) {
        return;
      }

      controller.abort("idle-timeout");
      cleanup();
      const timeoutSeconds = Math.round(idleTimeoutMs / 1000);
      const message = receivedAnyEvent
        ? `处理超时：学习引擎处理时间较长，超过 ${timeoutSeconds} 秒没有新的进度。请稍后重试或换一种问法。`
        : `连接超时：超过 ${timeoutSeconds} 秒仍未连接到学习引擎。请检查后端服务或稍后重试。`;
      onError?.(
        new ChatConnectionError(
          message,
          {
            attempts: 1,
            retryable: false,
            receivedAnyEvent,
            reason: receivedAnyEvent ? "timeout" : "connect_timeout",
          }
        )
      );
    }, idleTimeoutMs);
  };

  scheduleIdleTimeout();
  const chatSessionId = options.sessionId ?? "default-session";
  const clientRequestId = String(options.clientRequestId || "").trim() || createChatClientRequestId();
  const sourcePolicy = String(options.sourcePolicy || "").trim();

  const openStream = async (hasAuthRetried = false, connectAttempt = 0): Promise<Response> => {
    try {
      const streamRequest = buildPublicApiRequest("streamChat", {
        body: {
          user_id: userId,
          session_id: chatSessionId,
          question,
          subject_id: options.notebookId ?? DEFAULT_NOTEBOOK_ID,
          thinking_mode: Boolean(options.thinkingMode),
          allow_web: Boolean(options.allowWeb),
          client_request_id: clientRequestId,
        },
      });
      const res = await fetch(`${API_BASE}${streamRequest.path}`, {
        method: streamRequest.method,
        headers: {
          "Content-Type": "application/json",
          "X-Client-Request-ID": clientRequestId,
          "X-Request-ID": clientRequestId,
          ...(sourcePolicy ? { "X-Source-Policy": sourcePolicy } : {}),
        },
        credentials: "include",
        body: JSON.stringify(streamRequest.body),
        signal: controller.signal,
      });

      if (res.status === 401 && !hasAuthRetried) {
        const refreshed = await refreshAuthSession();
        if (refreshed) {
          return openStream(true, connectAttempt);
        }
      }

      if (
        CHAT_CONNECT_RETRY_STATUS.has(res.status) &&
        connectAttempt < maxConnectRetries
      ) {
        options.onRetry?.(connectAttempt + 1, maxConnectRetries);
        await wait(400 * (connectAttempt + 1));
        return openStream(hasAuthRetried, connectAttempt + 1);
      }

      if (!isExpectedPublicApiStatus(res.status, streamRequest.successStatuses)) {
        throw new ChatConnectionError(
          await readPublicApiStatusError(res, streamRequest.path, streamRequest.successStatuses),
          {
            attempts: connectAttempt + 1,
            retryable: false,
            status: res.status,
            receivedAnyEvent: false,
            reason: "chat_stream_status_contract_violation",
          }
        );
      }

      return res;
    } catch (error) {
      if (
        !(error instanceof DOMException && error.name === "AbortError") &&
        connectAttempt < maxConnectRetries
      ) {
        options.onRetry?.(connectAttempt + 1, maxConnectRetries);
        await wait(400 * (connectAttempt + 1));
        return openStream(hasAuthRetried, connectAttempt + 1);
      }
      throw error;
    }
  };

  const emitAsyncJobStatus = (detail: string, job?: { jobId: string; requestId?: string }) => {
    onEvent({
      event: "status",
      data: {
        stream_stage: "chat_async_job",
        stage_label: "后台处理",
        status: "running",
        streaming_mode: "sync",
        detail,
        job_id: job?.jobId,
        request_id: job?.requestId,
        session_id: chatSessionId,
      },
    });
  };

  const emitCompletedChatResponse = (response: Record<string, unknown>) => {
    onEvent({ event: "explanation", data: response });

    if (
      (Array.isArray(response.quiz_items) && response.quiz_items.length > 0) ||
      response.quiz_request ||
      response.quiz_clarification
    ) {
      onEvent({
        event: "quiz",
        data: {
          quiz_items: Array.isArray(response.quiz_items) ? response.quiz_items : [],
          quiz_request: response.quiz_request,
          quiz_clarification: response.quiz_clarification,
          final_answer: response.final_answer,
          session_id: response.session_id,
          subject_id: response.subject_id ?? options.notebookId ?? DEFAULT_NOTEBOOK_ID,
        },
      });
    }

    if (response.memory) {
      onEvent({
        event: "memory",
        data: {
          memory: response.memory,
          session_id: response.session_id,
        },
      });
    }

    onEvent({ event: "done", data: { message: "处理完成" } });
    cleanup();
    onDone?.();
  };

  const rememberPendingChatJob = (
    eventName: string,
    eventPayload: Record<string, unknown>
  ) => {
    const isPendingExplanation =
      eventName === "explanation" &&
      eventPayload.status === CHAT_RESPONSE_STATUSES.PENDING;
    const isPendingStatus =
      eventName === "status" &&
      eventPayload.stream_stage === "chat_async_job" &&
      typeof eventPayload.job_id === "string" &&
      Boolean(eventPayload.job_id.trim());
    if (!isPendingExplanation && !isPendingStatus) {
      return;
    }

    if (
      typeof eventPayload.job_id === "string" &&
      eventPayload.job_id.trim()
    ) {
      pendingChatJob = {
        jobId: eventPayload.job_id.trim(),
        retryAfterMs: boundedChatJobRetryAfterMs(eventPayload.retry_after_ms),
        requestId:
          typeof eventPayload.request_id === "string"
            ? eventPayload.request_id
            : undefined,
      };
    }
  };

  const pollPendingChatJob = async (
    jobId: string,
    retryAfterMs: number,
    requestId?: string,
    hasAuthRetried = false,
  ): Promise<void> => {
    const deadlineAt = Date.now() + CHAT_JOB_MAX_POLL_MS;
    let nextDelayMs = boundedChatJobRetryAfterMs(retryAfterMs);
    let fallbackToGet = false;
    let shouldDelayBeforePoll = true;
    emitAsyncJobStatus("后台任务已入队，正在等待 AI Worker 返回结果。", { jobId, requestId });

    while (!finished && !controller.signal.aborted && Date.now() < deadlineAt) {
      if (shouldDelayBeforePoll) {
        await wait(nextDelayMs);
      }
      shouldDelayBeforePoll = true;
      if (finished || controller.signal.aborted) {
        return;
      }
      scheduleIdleTimeout();

      const pollRequest = fallbackToGet
        ? buildPublicApiRequest("getChatJob", { pathParams: { job_id: jobId } })
        : buildPublicApiRequest("pollChatJob", { pathParams: { job_id: jobId } });
      const response = await fetch(`${API_BASE}${pollRequest.path}`, {
        method: pollRequest.method,
        headers: {
          "Content-Type": "application/json",
          "X-Client-Request-ID": clientRequestId,
          "X-Request-ID": requestId || clientRequestId,
        },
        credentials: "include",
        body: pollRequest.body === undefined ? undefined : JSON.stringify(pollRequest.body),
        signal: controller.signal,
      });

      if (response.status === 401 && !hasAuthRetried) {
        const refreshed = await refreshAuthSession();
        if (refreshed) {
          return pollPendingChatJob(jobId, nextDelayMs, requestId, true);
        }
      }

      if (!fallbackToGet && (response.status === 404 || response.status === 405)) {
        fallbackToGet = true;
        shouldDelayBeforePoll = false;
        emitAsyncJobStatus("POST 轮询暂不可用，已切换 GET 轮询。", { jobId, requestId });
        continue;
      }

      if (!isExpectedPublicApiStatus(response.status, pollRequest.successStatuses)) {
        throw new ChatConnectionError(
          await readPublicApiStatusError(response, pollRequest.path, pollRequest.successStatuses),
          {
            attempts: 1,
            retryable: false,
            status: response.status,
            receivedAnyEvent,
            reason: "chat_job_http_status_contract_violation",
            jobId,
            requestId,
          }
        );
      }

      const job = await response.json().catch(() => ({}));
      const jobRequestId =
        typeof job.request_id === "string" && job.request_id.trim()
          ? job.request_id.trim()
          : requestId;
      const jobRetryAfterMs = optionalChatRetryAfterMs(job.retry_after_ms);
      nextDelayMs = boundedChatJobRetryAfterMs(job.retry_after_ms ?? nextDelayMs);

      if (job.status === CHAT_JOB_RESPONSE_STATUSES.COMPLETED && job.response && typeof job.response === "object") {
        emitCompletedChatResponse(job.response as Record<string, unknown>);
        return;
      }

      if (job.status === CHAT_JOB_RESPONSE_STATUSES.FAILED) {
        const errorPayload =
          job.error && typeof job.error === "object" && !Array.isArray(job.error)
            ? (job.error as Record<string, unknown>)
            : { error: job.error };
        const errorRecord = errorPayload as Record<string, unknown>;
        throw buildChatStreamFailure(
          {
            ...errorRecord,
            job_id: typeof job.job_id === "string" ? job.job_id : jobId,
            request_id: jobRequestId,
            retry_after_ms: jobRetryAfterMs ?? nextDelayMs,
            retryable:
              optionalApiBoolean(job.retryable) ??
              optionalApiBoolean(errorRecord.retryable) ??
              false,
          },
          receivedAnyEvent
        );
      }

      if (job.status !== CHAT_JOB_RESPONSE_STATUSES.PENDING) {
        const actualStatus = typeof job.status === "string" && job.status.trim() ? job.status.trim() : "missing";
        throw buildChatStreamFailure(
          {
            error: `Chat job returned non-contract status ${actualStatus}`,
            reason: "chat_job_status_contract_violation",
            actual_status: actualStatus,
            job_id: typeof job.job_id === "string" ? job.job_id : jobId,
            request_id: jobRequestId,
            retry_after_ms: jobRetryAfterMs ?? nextDelayMs,
            retryable: false,
          },
          receivedAnyEvent
        );
      }

      emitAsyncJobStatus("后台任务仍在处理，继续按 retry_after_ms 轮询。", {
        jobId,
        requestId: jobRequestId,
      });
    }

    throw new ChatConnectionError("答案仍在生成中，请稍后重试获取结果。", {
      attempts: 1,
      retryable: true,
      receivedAnyEvent,
      reason: "chat_job_poll_timeout",
    });
  };

  openStream()
    .then(async (res) => {
      if (!res.ok) {
        throw new Error(await readErrorMessage(res));
      }
      const reader = res.body?.getReader();
      if (!reader) throw new Error("无法读取响应流");

      const decoder = new TextDecoder();
      let buffer = "";
      let currentEvent = "";
      let dataLines: string[] = [];

      const dispatchSseMessage = async (): Promise<boolean> => {
        if (dataLines.length === 0) {
          currentEvent = "";
          return false;
        }
        const eventName = currentEvent || "message";
        const raw = dataLines.join("\n");
        currentEvent = "";
        dataLines = [];
        receivedAnyEvent = true;
        let parsedData: unknown = raw;
        try {
          parsedData = JSON.parse(raw);
        } catch {
          parsedData = raw;
        }
        const eventPayload =
          parsedData && typeof parsedData === "object" && !Array.isArray(parsedData)
            ? (parsedData as Record<string, unknown>)
            : {};
        rememberPendingChatJob(eventName, eventPayload);

        if (eventName === "error") {
          onEvent({ event: eventName, data: parsedData });
          cleanup();
          onError?.(buildChatStreamFailure(parsedData, receivedAnyEvent));
          return true;
        }

        if (eventName === "explanation" && eventPayload.status === CHAT_RESPONSE_STATUSES.FAILED) {
          onEvent({ event: eventName, data: parsedData });
          cleanup();
          onError?.(
            buildChatStreamFailure(
              {
                ...eventPayload,
                error: eventPayload.error ?? eventPayload.final_answer,
                reason: eventPayload.reason ?? eventPayload.streaming_degraded_reason ?? "chat_stream_failed",
                retryable: optionalApiBoolean(eventPayload.retryable) ?? false,
              },
              receivedAnyEvent
            )
          );
          return true;
        }

        if (eventName === "done") {
          if (pendingChatJob) {
            await pollPendingChatJob(
              pendingChatJob.jobId,
              pendingChatJob.retryAfterMs,
              pendingChatJob.requestId
            );
            return true;
          }
          onEvent({ event: eventName, data: parsedData });
          cleanup();
          onDone?.();
          return true;
        }

        onEvent({ event: eventName, data: parsedData });
        return false;
      };

      const consumeSseLine = async (rawLine: string): Promise<boolean> => {
        const line = rawLine.endsWith("\r") ? rawLine.slice(0, -1) : rawLine;
        if (!line) {
          return dispatchSseMessage();
        }
        if (line.startsWith(":")) {
          return false;
        }
        if (line.startsWith("event:")) {
          currentEvent = line.slice(6).trim();
          return false;
        }
        if (line.startsWith("data:")) {
          dataLines.push(line.slice(5).trimStart());
          return false;
        }
        return false;
      };

      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        scheduleIdleTimeout();

        buffer += decoder.decode(value, { stream: true });
        const lines = buffer.split("\n");
        buffer = lines.pop() ?? "";

        for (const line of lines) {
          if (await consumeSseLine(line)) {
            return;
          }
        }
      }

      const remaining = decoder.decode();
      if (remaining) {
        buffer += remaining;
      }
      if (buffer && await consumeSseLine(buffer)) {
        return;
      }
      if (dataLines.length > 0 && await dispatchSseMessage()) {
        return;
      }

      if (pendingChatJob) {
        await pollPendingChatJob(
          pendingChatJob.jobId,
          pendingChatJob.retryAfterMs,
          pendingChatJob.requestId
        );
        return;
      }

      cleanup();
      onDone?.();
    })
    .catch((err) => {
      cleanup();
      if (err.name !== "AbortError") {
        if (err instanceof ChatConnectionError) {
          onError?.(err);
          return;
        }
        const attempts = maxConnectRetries + 1;
        const message = receivedAnyEvent
          ? `连接中断：学习引擎已经开始处理，本轮不会自动重发以避免重复执行。${normalizeErrorMessage(err)} 你可以直接手动重试。`
          : buildChatConnectionFailureMessage(err, attempts);
        onError?.(
          new ChatConnectionError(message, {
            attempts,
            retryable: !receivedAnyEvent,
            receivedAnyEvent,
            reason: receivedAnyEvent ? "stream_interrupted" : "connect_failed",
          })
        );
      }
    });

  return controller;
}

// ============================================================
// Upload — 文件上传
// ============================================================

export interface UploadResult {
  filename: string;
  total_pages: number;
  total_chunks: number;
  message: string;
}

/**
 * 上传 PDF 文件到后端
 */
export async function uploadPDF(file: File): Promise<UploadResult> {
  const uploadRequest = buildPublicApiRequest("uploadPdf", {
    body: { file: file.name },
  });
  const formData = new FormData();
  formData.append("file", file);

  const res = await fetch(`${API_BASE}${uploadRequest.path}`, {
    method: uploadRequest.method,
    body: formData,
    credentials: "include",
  });

  if (res.status === 401 && (await refreshAuthSession())) {
    return uploadPDF(file);
  }

  if (!(uploadRequest.successStatuses as readonly number[]).includes(res.status)) {
    const err = await res.json().catch(() => ({
      detail: `Unexpected response status ${res.status} for ${uploadRequest.path}; expected ${uploadRequest.successStatuses.join(", ")}`,
    }));
    throw new Error(err.detail);
  }

  return res.json() as Promise<UploadResult>;
}

// ============================================================
// Notebooks — 笔记本管理
// Wire 兼容说明：前端 adapter 走 /notebooks 主路径，payload 仍使用 subject_id。
// Java gateway 继续保留 /subjects 作为 legacy 兼容入口。
// 页面和组件层只应消费 notebook-first 类型与函数。
// ============================================================

/** 获取所有笔记本 */
export function fetchNotebooks(): Promise<Notebook[]> {
  return publicApiClient.request("listNotebooks").then((items) => items.map(normalizeNotebookWire));
}

/**
 * @deprecated 普通用户已不能维护系统默认知识库；保留一轮仅用于 wire 兼容。
 */
export function createNotebook(
  name: string,
  icon?: string,
  description?: string
): Promise<Notebook> {
  return publicApiClient
    .request("createNotebook", { body: { name, icon, description } })
    .then(normalizeNotebookWire);
}

/**
 * @deprecated 普通用户已不能维护系统默认知识库；保留一轮仅用于 wire 兼容。
 */
export function deleteNotebook(notebookId: string): Promise<{ message: string }> {
  return publicApiClient.request("deleteNotebook", {
    pathParams: { subject_id: notebookId },
  });
}

/**
 * @deprecated 普通用户已不能维护系统默认知识库；保留一轮仅用于 wire 兼容。
 */
export function updateNotebook(
  notebookId: string,
  payload: Pick<Notebook, "name" | "icon" | "description">
): Promise<Notebook> {
  return publicApiClient
    .request("updateNotebook", {
      pathParams: { subject_id: notebookId },
      body: payload,
    })
    .then(normalizeNotebookWire);
}

/**
 * @deprecated 默认知识库由系统 seed/admin 维护；普通用户入口已禁用。
 */
export function generateNotebookKnowledgeBase(
  notebookId: string
): Promise<{ chapters: number; total_chunks: number; message: string }> {
  return publicApiClient.request("generateNotebookKnowledgeBase", {
    pathParams: { subject_id: notebookId },
  });
}

export async function fetchNotebookKnowledgeStatus(
  notebookId: string
): Promise<NotebookKnowledgeStatus> {
  const payload = await publicApiClient.request("notebookKnowledgeStatus", {
    pathParams: { subject_id: notebookId },
  });
  return {
    notebookId: payload.subject_id || notebookId,
    collection_name: payload.collection_name ?? "",
    doc_count: payload.doc_count,
    shared_doc_count:
      typeof payload.shared_doc_count === "number"
        ? payload.shared_doc_count
        : payload.doc_count,
    personal_doc_count:
      typeof payload.personal_doc_count === "number" ? payload.personal_doc_count : 0,
    chapter_count: typeof payload.chapter_count === "number" ? payload.chapter_count : 0,
    exam_pattern_count:
      typeof payload.exam_pattern_count === "number" ? payload.exam_pattern_count : 0,
    question_count: typeof payload.question_count === "number" ? payload.question_count : 0,
    url_count: typeof payload.url_count === "number" ? payload.url_count : 0,
    pdf_count: typeof payload.pdf_count === "number" ? payload.pdf_count : 0,
    personal_pdf_count:
      typeof payload.personal_pdf_count === "number" ? payload.personal_pdf_count : 0,
    personal_url_count:
      typeof payload.personal_url_count === "number" ? payload.personal_url_count : 0,
    personal_ready: toApiBoolean(payload.personal_ready),
    embedding_ready: toApiBoolean(payload.embedding_ready),
    coverage_score:
      typeof payload.coverage_score === "number" ? payload.coverage_score : 0,
    coverage_level:
      payload.coverage_level ??
      (payload.doc_count > 0
        ? NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.SPARSE
        : NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS.EMPTY),
    missing_doc_types: Array.isArray(payload.missing_doc_types)
      ? payload.missing_doc_types.filter((item): item is string => typeof item === "string")
      : [],
    suggested_actions: Array.isArray(payload.suggested_actions)
      ? payload.suggested_actions.filter((item): item is string => typeof item === "string")
      : [],
    retrieval_ready:
      optionalApiBoolean(payload.retrieval_ready) ??
      (toApiBoolean(payload.embedding_ready) && payload.doc_count > 0),
  };
}

/** 上传 PDF 到指定笔记本 */
export async function uploadPDFToNotebook(
  file: File,
  notebookId: string
): Promise<NotebookUploadResult> {
  const uploadRequest = buildPublicApiRequest("uploadPdf", {
    body: { file: file.name, subject_id: notebookId },
  });
  const formData = new FormData();
  formData.append("file", file);
  formData.append("subject_id", notebookId);

  const res = await fetch(`${API_BASE}${uploadRequest.path}`, {
    method: uploadRequest.method,
    body: formData,
    credentials: "include",
  });

  if (res.status === 401 && (await refreshAuthSession())) {
    return uploadPDFToNotebook(file, notebookId);
  }

  if (!(uploadRequest.successStatuses as readonly number[]).includes(res.status)) {
    const err = await res.json().catch(() => ({
      detail: `Unexpected response status ${res.status} for ${uploadRequest.path}; expected ${uploadRequest.successStatuses.join(", ")}`,
    }));
    throw new Error(err.detail);
  }

  const payload = (await res.json()) as NotebookUploadWireResult;
  return {
    filename: payload.filename,
    total_pages: payload.total_pages,
    total_chunks: payload.total_chunks,
    message: payload.message,
    notebookId: payload.subject_id ?? notebookId,
  };
}

/** 上传网址集合到指定笔记本 */
export async function ingestNotebookUrls(
  notebookId: string,
  urls: string[]
): Promise<NotebookUrlIngestResult> {
  const payload = await publicApiClient.request("uploadUrls", {
    body: { subject_id: notebookId, urls },
  });

  return {
    total_urls: payload.total_urls ?? 0,
    successful_urls: payload.successful_urls ?? 0,
    total_chunks: payload.total_chunks ?? 0,
    notebookId: payload.subject_id ?? notebookId,
    message: payload.message,
  };
}

/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const fetchSubjects = fetchNotebooks;
/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const createSubject = createNotebook;
/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const deleteSubject = deleteNotebook;
/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const updateSubject = updateNotebook;
/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const generateKnowledgeBase = generateNotebookKnowledgeBase;
/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const uploadPDFWithSubject = uploadPDFToNotebook;
/**
 * @deprecated 兼容一轮迁移，新的前端代码应统一使用 notebook-first API。
 */
export const ingestUrls = ingestNotebookUrls;

// ============================================================
// User Data — 学习记忆 / 历史记录 / 最新题包
// ============================================================

interface SessionPayload {
  id: string;
  subject_id: string;
  title: string;
  messages: Message[];
  latest_quiz?: QuizItem[];
  session_memory?: {
    summary_text?: string;
    active_topic?: string;
    current_goal?: string;
    open_loops?: string[];
    resolved_points?: string[];
    last_question_type?: string;
    last_updated_at?: string;
  };
  updated_at: string;
}

function normalizeStringList(value: unknown): string[] {
  if (Array.isArray(value)) {
    return value
      .map((item) => stripMarkdownArtifacts(String(item ?? "")))
      .filter((item) => item.length > 0);
  }

  if (typeof value === "string" && value.trim()) {
    return [stripMarkdownArtifacts(value)];
  }

  return [];
}

export function stripMarkdownArtifacts(value: string): string {
  return String(value ?? "")
    .replace(/\[([^\]]+)\]\([^)]+\)/g, "$1")
    .replace(/`([^`]+)`/g, "$1")
    .replace(/(^|\s)#{1,6}\s*/g, "$1")
    .replace(/(^|\s)(?:-{3,}|\*{3,}|_{3,})(?=\s|$)/g, "$1")
    .split(/\r?\n/)
    .filter((line) => !line.trim().startsWith("```"))
    .filter((line) => !/^\s*(?:-{3,}|\*{3,}|_{3,})\s*$/.test(line))
    .map((line) =>
      line
        .replace(/^\s{0,3}#{1,6}\s*/g, "")
        .replace(/^\s*[-*+]\s+/g, "")
        .replace(/^\s*\d+[\.)、]\s+/g, "")
        .replace(/^\s*>\s?/g, "")
        .replace(/\*\*|__|\*|_/g, "")
        .replace(/\s{2,}/g, " ")
        .trim()
    )
    .filter(Boolean)
    .join("\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

export function normalizeExplanationPayload(
  payload?: Partial<Explanation> | null
): Explanation | undefined {
  if (!payload || typeof payload !== "object") {
    return undefined;
  }

  const normalized: Explanation = {
    topic: typeof payload.topic === "string" ? stripMarkdownArtifacts(payload.topic) : "",
    thinking: typeof payload.thinking === "string" ? stripMarkdownArtifacts(payload.thinking) : "",
    steps: normalizeStringList(payload.steps),
    mistakes: typeof payload.mistakes === "string" ? stripMarkdownArtifacts(payload.mistakes) : "",
    similar: normalizeStringList(payload.similar),
  };

  if (
    !normalized.topic &&
    !normalized.thinking &&
    normalized.steps.length === 0 &&
    !normalized.mistakes &&
    normalized.similar.length === 0
  ) {
    return undefined;
  }

  return normalized;
}

function normalizeMessagePayload(payload: unknown): Message | null {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return null;
  }

  const message = payload as Partial<Message> & {
    question_type?: unknown;
    quiz_request?: unknown;
    quiz_clarification?: unknown;
  };
  const role = message.role === "assistant" ? "assistant" : "user";
  const content = typeof message.content === "string" ? stripMarkdownArtifacts(message.content) : "";
  const timestamp =
    typeof message.timestamp === "number" ? message.timestamp : Date.now();
  const questionType =
    typeof message.questionType === "string"
      ? message.questionType
      : typeof message.question_type === "string"
        ? message.question_type
        : undefined;
  const route = typeof message.route === "string" ? message.route : undefined;

  return {
    role,
    content,
    timestamp,
    explanation: normalizeExplanationPayload(message.explanation),
    quiz: Array.isArray(message.quiz) ? message.quiz : undefined,
    quizRequest:
      message.quizRequest && typeof message.quizRequest === "object"
        ? (message.quizRequest as QuizRequestResolution)
        : message.quiz_request && typeof message.quiz_request === "object"
          ? (message.quiz_request as QuizRequestResolution)
        : undefined,
    quizClarification:
      message.quizClarification && typeof message.quizClarification === "object"
        ? (message.quizClarification as QuizClarificationPanel)
        : message.quiz_clarification && typeof message.quiz_clarification === "object"
          ? (message.quiz_clarification as QuizClarificationPanel)
        : undefined,
    process:
      message.process && typeof message.process === "object"
        ? (message.process as MessageProcess)
        : undefined,
    questionType,
    route,
  };
}

function normalizeSessionMemory(
  sessionMemory?: SessionPayload["session_memory"] | null
): SessionMemory | undefined {
  if (!sessionMemory || typeof sessionMemory !== "object") {
    return undefined;
  }

  const normalized: SessionMemory = {
    summaryText:
      typeof sessionMemory.summary_text === "string"
        ? sessionMemory.summary_text
        : "",
    activeTopic:
      typeof sessionMemory.active_topic === "string"
        ? sessionMemory.active_topic
        : "",
    currentGoal:
      typeof sessionMemory.current_goal === "string"
        ? sessionMemory.current_goal
        : "",
    openLoops: Array.isArray(sessionMemory.open_loops)
      ? sessionMemory.open_loops.filter(
          (item): item is string => typeof item === "string" && item.trim().length > 0
        )
      : [],
    resolvedPoints: Array.isArray(sessionMemory.resolved_points)
      ? sessionMemory.resolved_points.filter(
          (item): item is string => typeof item === "string" && item.trim().length > 0
        )
      : [],
    lastQuestionType:
      typeof sessionMemory.last_question_type === "string"
        ? sessionMemory.last_question_type
        : "",
    lastUpdatedAt:
      typeof sessionMemory.last_updated_at === "string"
        ? sessionMemory.last_updated_at
        : "",
  };

  if (
    !normalized.summaryText &&
    !normalized.activeTopic &&
    !normalized.currentGoal &&
    normalized.openLoops.length === 0 &&
    normalized.resolvedPoints.length === 0
  ) {
    return undefined;
  }

  return normalized;
}

export function fetchUserMemory(userId: string): Promise<Memory> {
  return publicApiClient.request("userMemory", { pathParams: { user_id: userId } }).then(normalizeMemoryPayload);
}

export function fetchKnowledgeMastery(
  userId: string,
  notebookId?: string,
  limit?: number
): Promise<KnowledgeMastery[]> {
  return publicApiClient.request("knowledgeMastery", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId, limit },
  })
    .then((payload) => (Array.isArray(payload.items) ? (payload.items as KnowledgeMastery[]) : []));
}

export function fetchLearningCenter(
  userId: string,
  notebookId?: string
): Promise<LearningCenterResponse> {
  return publicApiClient.request("learningCenter", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId },
  }) as Promise<LearningCenterResponse>;
}

export function fetchUserProfile(userId: string): Promise<UserProfile> {
  return publicApiClient.request("getUserProfile", { pathParams: { user_id: userId } });
}

export function updateUserProfile(
  userId: string,
  payload: Partial<
    Pick<
      UserProfile,
      "display_name" | "agent_style_name" | "agent_style_prompt" | "onboarding_completed"
    >
  >
): Promise<UserProfile> {
  return publicApiClient.request("updateUserProfile", {
    pathParams: { user_id: userId },
    body: payload,
  });
}

export async function fetchSessions(userId: string): Promise<ChatSession[]> {
  const sessions = await publicApiClient.request("listSessions", { pathParams: { user_id: userId } });
  return sessions.map((session) => ({
    id: session.id,
    title: session.title,
    notebookId: session.subject_id,
    updatedAt: Date.parse(session.updated_at ?? "") || Date.now(),
    messages: Array.isArray(session.messages)
      ? session.messages
          .map((message) => normalizeMessagePayload(message))
          .filter((message): message is Message => Boolean(message))
      : [],
    sessionMemory: normalizeSessionMemory(session.session_memory as SessionPayload["session_memory"]),
    latestQuiz: Array.isArray(session.latest_quiz) ? (session.latest_quiz as unknown as QuizItem[]) : [],
  }));
}

export function deleteSession(userId: string, sessionId: string) {
  return publicApiClient.request("deleteSession", {
    pathParams: { user_id: userId, session_id: sessionId },
  });
}

export async function fetchLatestQuiz(userId: string, notebookId?: string): Promise<QuizItem[]> {
  const payload = await publicApiClient.request("latestQuiz", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId },
  });
  return normalizeQuizItems(payload.quiz_items);
}

export async function fetchLatestQuizBundle(
  userId: string,
  notebookId?: string
): Promise<{ sessionId: string; notebookId: string; quizItems: QuizItem[] }> {
  const payload = await publicApiClient.request("latestQuiz", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId },
  });
  return {
    sessionId: typeof payload.session_id === "string" ? payload.session_id : "",
    notebookId:
      typeof payload.subject_id === "string" ? payload.subject_id : DEFAULT_NOTEBOOK_ID,
    quizItems: normalizeQuizItems(payload.quiz_items),
  };
}

export function fetchPracticeRecommendations(
  userId: string,
  notebookId?: string,
  limit?: number
): Promise<PracticeRecommendationPayload> {
  return publicApiClient.request("practiceRecommendations", {
    pathParams: { user_id: userId },
    query: { subject_id: notebookId, limit },
  }).then((payload) => ({
    notebookId: payload.subject_id,
    items: normalizeQuizItems(payload.items),
  }));
}

export function submitPracticeAttempt(payload: {
  user_id: string;
  session_id?: string;
  subject_id?: string;
  quiz_item: QuizItem;
  selected_option: OptionKey;
  client_request_id?: string;
}): Promise<PracticeAttemptResult> {
  return publicApiClient.request("submitPracticeAttempt", {
    body: {
      user_id: payload.user_id,
      session_id: payload.session_id,
      subject_id: payload.subject_id,
      quiz_item: payload.quiz_item as unknown as Record<string, unknown>,
      selected_option: payload.selected_option,
      client_request_id: payload.client_request_id,
    },
  }).then(normalizePracticeAttemptResult);
}

export function createPracticePack(payload: {
  user_id: string;
  session_id?: string;
  subject_id?: string;
  request_text: string;
  current_practice_question?: QuizItem | null;
  last_practice_pack?: QuizItem[];
  context?: Record<string, unknown>;
}): Promise<PracticePackResponsePayload> {
  return publicApiClient.request("createPracticePack", {
    body: {
      user_id: payload.user_id,
      session_id: payload.session_id,
      subject_id: payload.subject_id ?? DEFAULT_NOTEBOOK_ID,
      request_text: payload.request_text,
      current_practice_question: payload.current_practice_question as unknown as Record<string, unknown> | null | undefined,
      last_practice_pack: (payload.last_practice_pack ?? []) as unknown as Record<string, unknown>[],
      context: payload.context ?? {},
    },
  }).then(normalizePracticePackResponse);
}

// ============================================================
// Model Config — 模型切换
// ============================================================

export function normalizeModelConfig(config: ModelConfig): ModelConfig {
  if (toApiBoolean(config.model_switching_enabled)) {
    return {
      ...config,
      model_switching_enabled: true,
    };
  }

  const lockedModelId = config.locked_model || config.current_model;
  const lockedModel =
    config.available_models.find((item) => item.id === lockedModelId) ??
    config.available_models.find((item) => item.id === config.current_model) ?? {
      id: lockedModelId,
      label: lockedModelId,
      provider: "OpenAI",
      family: "GPT",
    };

  return {
    ...config,
    current_model: lockedModel.id,
    available_models: [lockedModel],
    model_switching_enabled: false,
    model_switching_status: config.model_switching_status ?? MODEL_SWITCHING_STATUSES.DEVELOPMENT,
    locked_model: lockedModel.id,
  };
}

export function fetchModelConfig(): Promise<ModelConfig> {
  return publicApiClient.request("getModelSettings").then(normalizeModelConfig);
}

/**
 * @deprecated 模型切换由 admin console 维护；普通用户入口已禁用。
 */
export function updateModelConfig(chatModel: string): Promise<ModelConfig> {
  return publicApiClient.request("updateModelSettings", {
    body: { chat_model: chatModel },
  }).then(normalizeModelConfig);
}

export function fetchModelHealth(chatModel?: string): Promise<ModelHealth> {
  return publicApiClient.request("modelHealth", {
    query: { chat_model: chatModel },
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
      health.supports_structured_output,
  }));
}

export function fetchLangSmithHealth(): Promise<LangSmithHealth> {
  return publicApiClient.request("langsmithHealth");
}
