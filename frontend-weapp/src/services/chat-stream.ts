import Taro from "@tarojs/taro";
import { clearAuthSession, getAccessToken } from "@/store/auth";
import { API_BASE, refreshAuthSession } from "@/services/api";
import { ApiTransportError, callApiTransport, isContainerTransportEnabled } from "@/services/api-transport";
import {
  boundedChatJobRetryAfterMs,
  buildDisplayAnswerContent,
  buildChatStreamPayload,
  chatJobPollDecision,
  createSSEParser,
  decodeUtf8,
  recordStreamChunkDiagnostics,
  recordStreamEventDiagnostics
} from "@/services/chat-stream-core";
import type { ChatStreamDiagnostics, Explanation, SSEEvent } from "@/types/api";
import {
  CHAT_JOB_RESPONSE_STATUSES,
  CHAT_RESPONSE_STATUSES,
  buildPublicApiRequest,
  type SourcePolicyValue
} from "../../../contracts/generated/typescript/runtime";

export { createSSEParser } from "@/services/chat-stream-core";

export interface ChatStreamPayload {
  user_id: string;
  session_id: string;
  question: string;
  subject_id: string;
  thinking_mode?: boolean;
  allow_web?: boolean;
  source_policy?: SourcePolicyValue;
  client_request_id?: string;
}

export interface ChatStreamHandlers {
  onEvent: (event: SSEEvent) => void;
  onDone?: () => void;
  onError?: (error: ChatStreamError) => void;
  idleTimeoutMs?: number;
}

export interface ChatStreamError extends Error {
  reason?: string;
  retryable?: boolean;
  statusCode?: number;
  status_code?: number;
  jobId?: string;
  job_id?: string;
  requestId?: string;
  request_id?: string;
  clientRequestId?: string;
  client_request_id?: string;
  callId?: string;
  call_id?: string;
  retryAfterMs?: number;
  retry_after_ms?: number;
}

interface ChatStreamErrorMetadata {
  reason?: string;
  retryable?: boolean;
  statusCode?: number;
  jobId?: string;
  requestId?: string;
  clientRequestId?: string;
  callId?: string;
  retryAfterMs?: number;
}

interface PendingStreamJob {
  jobId: string;
  retryAfterMs?: number;
}

const MIN_CHAT_REQUEST_TIMEOUT_MS = 120000;
const CHAT_REQUEST_TIMEOUT_BUFFER_MS = 15000;
const STREAM_DIAGNOSTICS_THROTTLE_MS = 750;
const CHAT_JOB_MAX_POLL_MS = 90000;

function chatRequestTimeoutMs(idleTimeoutMs: number) {
  return Math.max(idleTimeoutMs + CHAT_REQUEST_TIMEOUT_BUFFER_MS, MIN_CHAT_REQUEST_TIMEOUT_MS);
}

function normalizeRequestError(error: any) {
  if (error instanceof ApiTransportError) {
    return "云端服务暂时繁忙，请稍后重试。";
  }
  const message = String(error?.errMsg || error?.message || "").trim();
  if (/timeout/i.test(message)) return "聊天响应超时，请稍后重试。";
  if (/abort|aborted|cancel/i.test(message)) return "聊天连接已中断";
  if (/callcontainer|102002|system error/i.test(message)) return "云端服务暂时繁忙，请稍后重试。";
  return message || "聊天连接中断";
}

function parseData(raw: string) {
  try {
    return JSON.parse(raw);
  } catch {
    return raw;
  }
}

function errorTextFromData(data: any) {
  if (typeof data?.error === "string") return data.error;
  if (typeof data?.reason === "string") return data.reason;
  if (typeof data?.detail === "string") return data.detail;
  if (data?.detail && typeof data.detail === "object" && typeof data.detail.message === "string") {
    return data.detail.message;
  }
  if (data?.detail && typeof data.detail === "object" && typeof data.detail.reason === "string") {
    return data.detail.reason;
  }
  if (typeof data?.final_answer === "string") return data.final_answer;
  return "模型处理失败";
}

function friendlyChatErrorFromData(data: any, statusCode: number) {
  const reason = String(data?.reason || data?.error_type || data?.streaming_degraded_reason || data?.detail?.reason || "").toLowerCase();
  if (reason === "timeout") return "模型响应超时，请稍后重试，或把问题拆小后再问。";
  if (reason === "model_unavailable") return "当前模型服务暂时不可用，请稍后重试。";
  const text = errorTextFromData(data);
  if (/callcontainer|102002|system error/i.test(text)) return "云端服务暂时繁忙，请稍后重试。";
  return text || `聊天请求失败（${statusCode}）`;
}

function errorReasonFromData(data: any, fallback: string) {
  return String(
    data?.reason ||
      data?.code ||
      data?.error_type ||
      data?.streaming_degraded_reason ||
      data?.detail?.reason ||
      fallback
  );
}

function errorStringFromData(data: any, ...keys: string[]) {
  for (const key of keys) {
    const direct = data?.[key];
    if (typeof direct === "string" && direct.trim()) return direct.trim();
    const nested = data?.detail?.[key];
    if (typeof nested === "string" && nested.trim()) return nested.trim();
  }
  return undefined;
}

function optionalApiBoolean(value: unknown): boolean | undefined {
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

function errorRetryableFromData(data: any, fallback?: boolean) {
  const direct = optionalApiBoolean(data?.retryable);
  if (direct !== undefined) return direct;
  const nested = optionalApiBoolean(data?.detail?.retryable);
  if (nested !== undefined) return nested;
  return fallback;
}

function optionalRetryAfterMs(value: unknown): number | undefined {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : undefined;
}

function errorRetryAfterMsFromData(data: any) {
  return optionalRetryAfterMs(
    data?.retry_after_ms ??
      data?.retryAfterMs ??
      data?.detail?.retry_after_ms ??
      data?.detail?.retryAfterMs
  );
}

function errorMetadataFromData(data: any, fallbackReason: string, fallbackRetryable?: boolean): ChatStreamErrorMetadata {
  return {
    reason: errorReasonFromData(data, fallbackReason),
    retryable: errorRetryableFromData(data, fallbackRetryable),
    jobId: errorStringFromData(data, "job_id", "jobId"),
    requestId: errorStringFromData(data, "request_id", "requestId"),
    clientRequestId: errorStringFromData(data, "client_request_id", "clientRequestId"),
    callId: errorStringFromData(data, "call_id", "callId"),
    retryAfterMs: errorRetryAfterMsFromData(data)
  };
}

function isExpectedContractStatus(statusCode: number, successStatuses?: readonly number[]) {
  return successStatuses && successStatuses.length > 0
    ? successStatuses.includes(statusCode)
    : statusCode >= 200 && statusCode < 300;
}

function isNonContractSuccessStatus(statusCode: number, successStatuses?: readonly number[]) {
  return statusCode >= 200 && statusCode < 300 && !isExpectedContractStatus(statusCode, successStatuses);
}

function unexpectedContractStatusMessage(path: string, statusCode: number, successStatuses?: readonly number[]) {
  return successStatuses && successStatuses.length > 0
    ? `Unexpected response status ${statusCode} for ${path}; expected ${successStatuses.join(", ")}`
    : `请求失败（${statusCode}）`;
}

function delay(ms: number) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function createChatClientRequestId() {
  return `weapp-chat-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

export function sendChatStream(payload: ChatStreamPayload, handlers: ChatStreamHandlers) {
  const clientRequestId = String(payload.client_request_id || "").trim() || createChatClientRequestId();
  const sourcePolicy = String(payload.source_policy || "").trim();
  const requestPayload = buildChatStreamPayload({
    ...payload,
    client_request_id: clientRequestId
  });
  let completed = false;
  let activeTask: Taro.RequestTask<any> | null = null;
  let timeoutId: ReturnType<typeof setTimeout> | null = null;
  let lastDiagnosticsEmitAt = 0;
  let pendingStreamJob: PendingStreamJob | null = null;
  let streamJobPollStarted = false;
  const idleTimeoutMs = handlers.idleTimeoutMs ?? 90000;
  const requestTimeoutMs = chatRequestTimeoutMs(idleTimeoutMs);
  const startedAt = Date.now();
  const diagnostics: ChatStreamDiagnostics = {
    transport: "chunked",
    chunkSupported: false,
    chunkCount: 0,
    parsedEventCount: 0,
    realTokenDeltaCount: 0,
    syntheticDeltaCount: 0,
    clientRequestId
  };

  const emitDiagnostics = (detail?: string, options: { force?: boolean } = {}) => {
    const now = Date.now();
    if (detail) diagnostics.detail = detail;
    if (
      !options.force &&
      lastDiagnosticsEmitAt > 0 &&
      now - lastDiagnosticsEmitAt < STREAM_DIAGNOSTICS_THROTTLE_MS
    ) {
      return;
    }
    lastDiagnosticsEmitAt = now;
    const diagnosticsPayload: ChatStreamDiagnostics = {
      ...diagnostics,
      detail: diagnostics.detail,
      elapsedMs: now - startedAt
    };
    handlers.onEvent({ event: "stream_diagnostics", data: diagnosticsPayload });
    const apiBase = process.env.TARO_APP_API_BASE || "";
    if (apiBase.includes("127.0.0.1") || apiBase.includes("localhost")) {
      console.info("[chat-stream]", diagnosticsPayload);
    }
  };

  const clearIdleTimer = () => {
    if (timeoutId) {
      clearTimeout(timeoutId);
      timeoutId = null;
    }
  };

  const fail = (message: string, metadata: ChatStreamErrorMetadata = {}) => {
    if (completed) return;
    completed = true;
    clearIdleTimer();
    const error = new Error(message) as ChatStreamError;
    const enriched = {
      ...metadata,
      requestId: metadata.requestId || diagnostics.requestId,
      clientRequestId: metadata.clientRequestId || diagnostics.clientRequestId,
      callId: metadata.callId || diagnostics.callId
    };
    Object.entries(enriched).forEach(([key, value]) => {
      if (value !== undefined && value !== null && value !== "") {
        (error as any)[key] = value;
      }
    });
    if (enriched.statusCode !== undefined) {
      error.status_code = enriched.statusCode;
    }
    if (enriched.jobId) {
      error.job_id = enriched.jobId;
    }
    if (enriched.requestId) {
      error.request_id = enriched.requestId;
    }
    if (enriched.clientRequestId) {
      error.client_request_id = enriched.clientRequestId;
    }
    if (enriched.callId) {
      error.call_id = enriched.callId;
    }
    if (enriched.retryAfterMs !== undefined) {
      error.retry_after_ms = enriched.retryAfterMs;
    }
    handlers.onError?.(error);
  };

  const finish = () => {
    if (completed) return;
    completed = true;
    clearIdleTimer();
    handlers.onDone?.();
  };

  const scheduleIdleTimer = () => {
    clearIdleTimer();
    if (idleTimeoutMs <= 0 || completed) return;
    timeoutId = setTimeout(() => {
      fail("聊天响应超时，请稍后重试。", { reason: "timeout", retryable: true });
      activeTask?.abort();
    }, idleTimeoutMs);
  };

  const startPendingStreamJobPolling = () => {
    if (!pendingStreamJob || streamJobPollStarted) return false;
    const job = pendingStreamJob;
    pendingStreamJob = null;
    streamJobPollStarted = true;
    clearIdleTimer();
    void pollChatJob(job.jobId, job.retryAfterMs).catch((error) => {
      fail(normalizeRequestError(error), {
        reason: "chat_job_poll_request_failed",
        retryable: true,
        jobId: job.jobId
      });
    });
    return true;
  };

  const rememberPendingStreamJob = (eventName: string, data: any) => {
    const isPendingExplanation =
      eventName === "explanation" && data?.status === CHAT_RESPONSE_STATUSES.PENDING;
    const isPendingStatus =
      eventName === "status" &&
      data?.stream_stage === "chat_async_job" &&
      typeof data?.job_id === "string" &&
      Boolean(data.job_id.trim());
    if (!isPendingExplanation && !isPendingStatus) return;

    const jobId = typeof data.job_id === "string" ? data.job_id.trim() : "";
    if (!jobId) return;
    const retryAfterMs = Number(data.retry_after_ms);
    pendingStreamJob = {
      jobId,
      retryAfterMs: Number.isFinite(retryAfterMs) ? retryAfterMs : undefined
    };
    diagnostics.degradedReason = "chat_async_job_pending";
    diagnostics.requestId = data.request_id || diagnostics.requestId;
  };

  const dispatchEvent = (eventName: string, rawData: string) => {
    const data = parseData(rawData);
    const diagnosticUpdate = recordStreamEventDiagnostics(
      diagnostics,
      eventName,
      data,
      Date.now() - startedAt
    );
    rememberPendingStreamJob(eventName, data);
    if (eventName === "done" && startPendingStreamJobPolling()) {
      emitDiagnostics("流式请求结束，继续轮询后台结果。", {
        force: true
      });
      return;
    }
    handlers.onEvent({ event: eventName, data });
    if (eventName === "answer_delta" || eventName === "done" || eventName === "error") {
      emitDiagnostics(eventName === "answer_delta" ? "收到回答片段" : "流式请求结束", {
        force: diagnosticUpdate.force || eventName === "done" || eventName === "error"
      });
    }
    if (eventName === "done") {
      finish();
    } else if (eventName === "error") {
      const metadata = errorMetadataFromData(data, "stream_error", false);
      diagnostics.degradedReason = metadata.reason;
      diagnostics.requestId = metadata.requestId || diagnostics.requestId;
      diagnostics.clientRequestId = metadata.clientRequestId || diagnostics.clientRequestId;
      diagnostics.callId = metadata.callId || diagnostics.callId;
      fail(errorTextFromData(data), metadata);
    }
  };

  const expireAuthSession = () => {
    clearAuthSession();
    Taro.reLaunch({ url: "/pages/login/index" });
    fail("登录已过期，请重新登录", { reason: "auth_expired", retryable: false });
  };

  const emitAsyncJobStatus = (detail: string, extra: Record<string, any> = {}) => {
    handlers.onEvent({
      event: "status",
      data: {
        stream_stage: "chat_async_job",
        stage_label: "云托管后台处理",
        detail,
        status: "running",
        streaming_mode: "sync",
        session_id: requestPayload.session_id,
        ...extra
      }
    });
    emitDiagnostics(detail, { force: true });
  };

  const dispatchCompletedSyncResponse = (result: any, detail = "同步请求已返回完整回答。") => {
    if (completed) return;
    const explanation = result.explanation as Explanation | undefined;
    diagnostics.parsedEventCount = (diagnostics.parsedEventCount || 0) + 1;
    emitDiagnostics(detail, { force: true });
    handlers.onEvent({
      event: "explanation",
      data: {
        final_answer: buildDisplayAnswerContent(result.final_answer || "", explanation),
        explanation,
        question_type: result.question_type,
        route: result.route,
        execution_mode: result.execution_mode,
        reasoning_summary: result.reasoning_summary,
        source_usage: result.source_usage,
        selected_model_profile: result.selected_model_profile,
        primary_model_id: result.primary_model_id,
        fallback_model_id: result.fallback_model_id,
        fallback_used: result.fallback_used,
        fallback_reason: result.fallback_reason,
        model_attempts: result.model_attempts,
        model_latency_ms: result.model_latency_ms,
        streaming_mode: result.streaming_mode,
        streaming_token_count: result.streaming_token_count,
        streaming_degraded_reason: result.streaming_degraded_reason,
        degraded: result.degraded,
        session_id: result.session_id,
        status: result.status,
        job_id: result.job_id,
        request_id: result.request_id,
        tool_calls: result.tool_calls,
        external_tool_calls: result.external_tool_calls,
        tool_invocation_trace: result.tool_invocation_trace,
        web_search_attempted: result.web_search_attempted,
        web_search_used: result.web_search_used,
        web_search_error: result.web_search_error
      }
    });
    if (
      (Array.isArray(result.quiz_items) && result.quiz_items.length > 0) ||
      result.quiz_clarification ||
      result.quiz_generation_status
    ) {
      handlers.onEvent({
        event: "quiz",
        data: {
          quiz_items: Array.isArray(result.quiz_items) ? result.quiz_items : [],
          quiz_request: result.quiz_request,
          quiz_clarification: result.quiz_clarification,
          quiz_generation_status: result.quiz_generation_status,
          final_answer: result.final_answer,
          session_id: result.session_id,
          subject_id: requestPayload.subject_id
        }
      });
    }
    if (result.memory) {
      handlers.onEvent({
        event: "memory",
        data: {
          memory: result.memory,
          session_id: result.session_id
        }
      });
    }
    handlers.onEvent({ event: "done", data: { message: "处理完成" } });
    finish();
  };

  const pollChatJob = async (jobId: string, retryAfterMs?: number, hasRetriedAuth = false) => {
    const deadlineAt = Date.now() + CHAT_JOB_MAX_POLL_MS;
    let nextDelayMs = boundedChatJobRetryAfterMs(retryAfterMs);
    let fallbackToGet = false;
    let shouldDelayBeforePoll = false;
    const shortId = (value?: string) => {
      const text = String(value || "").trim();
      return text ? text.slice(0, 12) : "";
    };
    const pollTraceExtra = () => ({
      job_id: jobId,
      request_id: diagnostics.requestId,
      client_request_id: diagnostics.clientRequestId,
      call_id: diagnostics.callId
    });
    const pollTraceSuffix = () => {
      const parts = [
        shortId(jobId) ? `job=${shortId(jobId)}` : "",
        shortId(diagnostics.requestId) ? `request=${shortId(diagnostics.requestId)}` : "",
        shortId(diagnostics.clientRequestId) ? `client=${shortId(diagnostics.clientRequestId)}` : "",
        shortId(diagnostics.callId) ? `call=${shortId(diagnostics.callId)}` : ""
      ].filter(Boolean);
      return parts.length ? ` 诊断：${parts.join(" · ")}` : "";
    };
    const emitPollStatus = (detail: string) => {
      emitAsyncJobStatus(`${detail}${pollTraceSuffix()}`, pollTraceExtra());
    };
    emitPollStatus("后台结果轮询中，正在联网搜索并整理答案。");
    while (!completed && Date.now() < deadlineAt) {
      if (shouldDelayBeforePoll) {
        await delay(nextDelayMs);
      }
      shouldDelayBeforePoll = true;
      if (completed) return;
      let response;
      const pollRequest = fallbackToGet
        ? buildPublicApiRequest("getChatJob", { pathParams: { job_id: jobId } })
        : buildPublicApiRequest("pollChatJob", { pathParams: { job_id: jobId } });
      try {
        response = await callApiTransport<any>(pollRequest.path, {
          method: pollRequest.method,
          data: pollRequest.body,
          header: {
            ...(pollRequest.method === "POST" ? { "Content-Type": "application/json" } : {}),
            "X-Client-Request-ID": clientRequestId,
            "X-Request-ID": diagnostics.requestId || clientRequestId,
            ...(getAccessToken() ? { Authorization: `Bearer ${getAccessToken()}` } : {})
          },
          timeout: requestTimeoutMs
        });
      } catch (error: any) {
        if (error instanceof ApiTransportError) {
          diagnostics.requestId = error.diagnostics.requestId;
          diagnostics.clientRequestId = error.diagnostics.clientRequestId;
          diagnostics.callId = error.diagnostics.callId;
          diagnostics.degradedReason = "cloud_container_job_poll_error";
          emitPollStatus("后台结果轮询暂时失败，稍后重试。");
          continue;
        }
        fail(normalizeRequestError(error), {
          reason: "chat_job_poll_request_failed",
          retryable: true,
          jobId
        });
        return;
      }

      if (response.statusCode === 401 && !hasRetriedAuth && (await refreshAuthSession())) {
        await pollChatJob(jobId, nextDelayMs, true);
        return;
      }
      if (response.statusCode === 401) {
        expireAuthSession();
        return;
      }
      diagnostics.requestId = response.data?.request_id || response.requestId || diagnostics.requestId;
      diagnostics.clientRequestId = response.clientRequestId || diagnostics.clientRequestId;
      diagnostics.callId = response.callId || diagnostics.callId;
      if (!fallbackToGet && (response.statusCode === 404 || response.statusCode === 405)) {
        fallbackToGet = true;
        diagnostics.degradedReason = "chat_job_post_poll_fallback_to_get";
        shouldDelayBeforePoll = false;
        emitPollStatus("POST 轮询暂不可用，已切换 GET 轮询。");
        continue;
      }
      if (!isExpectedContractStatus(response.statusCode, pollRequest.successStatuses)) {
        const nonContractSuccess = isNonContractSuccessStatus(response.statusCode, pollRequest.successStatuses);
        const metadata = errorMetadataFromData(
          response.data,
          nonContractSuccess ? "chat_job_http_status_contract_violation" : "chat_job_http_error",
          response.statusCode >= 500
        );
        const reason = metadata.reason || "chat_job_http_error";
        diagnostics.degradedReason = reason;
        fail(
          nonContractSuccess
            ? unexpectedContractStatusMessage(pollRequest.path, response.statusCode, pollRequest.successStatuses)
            : friendlyChatErrorFromData(response.data, response.statusCode),
          {
            ...metadata,
            statusCode: response.statusCode,
            jobId: metadata.jobId || jobId
          }
        );
        return;
      }

      const job = response.data || {};
      const decision = chatJobPollDecision(job, nextDelayMs);
      nextDelayMs = decision.retryAfterMs;
      if (decision.status === CHAT_JOB_RESPONSE_STATUSES.COMPLETED) {
        dispatchCompletedSyncResponse(decision.response, "后台答案已完成。");
        return;
      }
      if (decision.status === CHAT_JOB_RESPONSE_STATUSES.FAILED) {
        const decisionError =
          decision.error && typeof decision.error === "object" && !Array.isArray(decision.error)
            ? decision.error
            : {};
        const errorPayload = {
          ...job,
          ...decisionError,
          retryable: job.retryable ?? (decisionError as Record<string, unknown>).retryable
        };
        const metadata = errorMetadataFromData(errorPayload, "chat_job_failed", false);
        const reason = metadata.reason || "chat_job_failed";
        diagnostics.degradedReason = reason;
        fail(friendlyChatErrorFromData(errorPayload, 500), {
          ...metadata,
          jobId: metadata.jobId || jobId,
          requestId: metadata.requestId || job.request_id || diagnostics.requestId
        });
        return;
      }
      emitPollStatus("仍在联网搜索并整理答案。");
    }
    fail("答案仍在生成中，请稍后重试获取结果。", {
      reason: "chat_job_poll_timeout",
      retryable: true,
      jobId
    });
  };

  const sendSyncFallback = async (
    hasRetried = false,
    degradedReason = "chunk_receiver_unavailable"
  ) => {
    diagnostics.transport =
      degradedReason.startsWith("cloud_container") ? "cloud_container_sync" : "sync_fallback";
    diagnostics.chunkSupported = false;
    diagnostics.degradedReason = degradedReason;
    emitDiagnostics(
      degradedReason.startsWith("cloud_container")
        ? "当前使用云托管容器调用，已切换同步请求。"
        : "当前环境未提供 chunk 接收能力，已切换同步请求。",
      { force: true }
    );
    try {
      const syncRequest = buildPublicApiRequest("chatSync", { body: requestPayload });
      const response = await callApiTransport<any>(syncRequest.path, {
        method: syncRequest.method,
        data: syncRequest.body,
        header: {
          "Content-Type": "application/json",
          "X-Client-Request-ID": clientRequestId,
          "X-Request-ID": clientRequestId,
          ...(sourcePolicy ? { "X-Source-Policy": sourcePolicy } : {}),
          ...(getAccessToken() ? { Authorization: `Bearer ${getAccessToken()}` } : {})
        },
        timeout: requestTimeoutMs
      });
      if (response.statusCode === 401 && !hasRetried && (await refreshAuthSession())) {
        return sendSyncFallback(true, degradedReason);
      }
      if (response.statusCode === 401) {
        expireAuthSession();
        return;
      }
      diagnostics.requestId = response.requestId;
      diagnostics.clientRequestId = response.clientRequestId;
      diagnostics.callId = response.callId;
      if (!isExpectedContractStatus(response.statusCode, syncRequest.successStatuses)) {
        const nonContractSuccess = isNonContractSuccessStatus(response.statusCode, syncRequest.successStatuses);
        const metadata = errorMetadataFromData(
          response.data,
          nonContractSuccess ? "chat_sync_status_contract_violation" : "cloud_container_http_error",
          response.statusCode >= 500
        );
        const reason = metadata.reason || "cloud_container_http_error";
        diagnostics.degradedReason = reason;
        diagnostics.requestId = metadata.requestId || diagnostics.requestId;
        diagnostics.clientRequestId = metadata.clientRequestId || diagnostics.clientRequestId;
        diagnostics.callId = metadata.callId || diagnostics.callId;
        emitDiagnostics("云托管聊天接口返回异常。", { force: true });
        fail(
          nonContractSuccess
            ? unexpectedContractStatusMessage(syncRequest.path, response.statusCode, syncRequest.successStatuses)
            : friendlyChatErrorFromData(response.data, response.statusCode),
          {
            ...metadata,
            statusCode: response.statusCode
          }
        );
        return;
      }
      const result = response.data || {};
      if (result.status === CHAT_RESPONSE_STATUSES.PENDING && result.job_id) {
        diagnostics.degradedReason = "chat_async_job_pending";
        diagnostics.requestId = result.request_id || diagnostics.requestId;
        await pollChatJob(result.job_id, result.retry_after_ms);
        return;
      }
      if (result.status === CHAT_RESPONSE_STATUSES.FAILED) {
        const metadata = errorMetadataFromData(result, "chat_sync_failed", false);
        const reason = metadata.reason || "chat_sync_failed";
        diagnostics.degradedReason = reason;
        fail(friendlyChatErrorFromData(result, 500), {
          ...metadata,
          jobId: metadata.jobId || result.job_id,
          requestId: metadata.requestId || result.request_id || diagnostics.requestId
        });
        return;
      }
      dispatchCompletedSyncResponse(result);
    } catch (error: any) {
      if (error instanceof ApiTransportError) {
        diagnostics.requestId = error.diagnostics.requestId;
        diagnostics.clientRequestId = error.diagnostics.clientRequestId;
        diagnostics.callId = error.diagnostics.callId;
        diagnostics.degradedReason = "cloud_container_error";
        const isCloudContainerSync = diagnostics.transport === "cloud_container_sync";
        emitDiagnostics(
          isCloudContainerSync ? "云托管同步调用异常，已停止本轮处理。" : "云托管调用异常，准备进行一次重试。",
          { force: true }
        );
        if (!isCloudContainerSync && !hasRetried && optionalApiBoolean(error.diagnostics.retryable)) {
          await delay(800);
          if (!completed) {
            return sendSyncFallback(true, "cloud_container_transport_retry");
          }
        }
        emitDiagnostics("云托管调用异常，已停止本轮处理。", { force: true });
        fail(normalizeRequestError(error), {
          reason: "cloud_container_error",
          retryable: optionalApiBoolean(error.diagnostics.retryable) ?? false,
          requestId: error.diagnostics.requestId,
          clientRequestId: error.diagnostics.clientRequestId,
          callId: error.diagnostics.callId
        });
        return;
      }
      fail(normalizeRequestError(error), { reason: "cloud_container_request_failed", retryable: true });
    }
  };

  const openStream = async (hasRetried = false) => {
    if (completed) return;
    if (isContainerTransportEnabled()) {
      await sendSyncFallback(hasRetried, "cloud_container_transport");
      return;
    }
    const decoder = typeof TextDecoder !== "undefined" ? new TextDecoder("utf-8") : null;
    const parser = createSSEParser((message) => dispatchEvent(message.event, message.data));
    scheduleIdleTimer();

    const streamRequest = buildPublicApiRequest("streamChat", { body: requestPayload });
    activeTask = Taro.request({
      url: `${API_BASE}${streamRequest.path}`,
      method: streamRequest.method,
      data: streamRequest.body,
      header: {
        "Content-Type": "application/json",
        Accept: "text/event-stream",
        "X-Client-Request-ID": clientRequestId,
        "X-Request-ID": clientRequestId,
        ...(sourcePolicy ? { "X-Source-Policy": sourcePolicy } : {}),
        ...(getAccessToken() ? { Authorization: `Bearer ${getAccessToken()}` } : {})
      },
      enableChunked: true,
      responseType: "arraybuffer",
      timeout: requestTimeoutMs
    });

    if (typeof activeTask.onChunkReceived !== "function") {
      activeTask.abort();
      await sendSyncFallback(hasRetried);
      return;
    }

    diagnostics.transport = "chunked";
    diagnostics.chunkSupported = true;
    emitDiagnostics("已建立 chunked 流式请求。", { force: true });

    activeTask.onChunkReceived((response) => {
      if (completed) return;
      scheduleIdleTimer();
      const diagnosticUpdate = recordStreamChunkDiagnostics(diagnostics, Date.now() - startedAt);
      emitDiagnostics("收到网络 chunk。", { force: diagnosticUpdate.force });
      parser.push(decodeUtf8(response.data, decoder));
    });

    activeTask
      .then(async (response) => {
        if (completed) return;
        clearIdleTimer();
        if (response.statusCode === 401 && !hasRetried && (await refreshAuthSession())) {
          await openStream(true);
          return;
        }
        if (response.statusCode === 401) {
          expireAuthSession();
          return;
        }
        if (!isExpectedContractStatus(response.statusCode, streamRequest.successStatuses)) {
          const nonContractSuccess = isNonContractSuccessStatus(response.statusCode, streamRequest.successStatuses);
          const metadata = errorMetadataFromData(
            response.data,
            nonContractSuccess ? "chat_stream_status_contract_violation" : "chat_stream_http_error",
            response.statusCode >= 500
          );
          diagnostics.degradedReason = metadata.reason;
          diagnostics.requestId = metadata.requestId || diagnostics.requestId;
          diagnostics.clientRequestId = metadata.clientRequestId || diagnostics.clientRequestId;
          diagnostics.callId = metadata.callId || diagnostics.callId;
          fail(
            nonContractSuccess
              ? unexpectedContractStatusMessage(streamRequest.path, response.statusCode, streamRequest.successStatuses)
              : `聊天请求失败（${response.statusCode}）`,
            {
              ...metadata,
              statusCode: response.statusCode
            }
          );
          return;
        }
        const remaining = decoder ? decoder.decode() : "";
        if (remaining) parser.push(remaining);
        parser.flush();
        if (streamJobPollStarted) {
          emitDiagnostics("chunked 流式请求完成，后台轮询继续。", { force: true });
          return;
        }
        if (startPendingStreamJobPolling()) {
          emitDiagnostics("chunked 流式请求完成，后台轮询继续。", { force: true });
          return;
        }
        emitDiagnostics("chunked 流式请求完成。", { force: true });
        finish();
      })
      .catch((error) => {
        if (!completed) {
          fail(normalizeRequestError(error), { reason: "chat_stream_request_failed", retryable: true });
        }
      });
  };

  openStream();

  return {
    abort() {
      completed = true;
      clearIdleTimer();
      activeTask?.abort();
    }
  };
}
