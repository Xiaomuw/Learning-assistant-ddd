import type { ChatProcessStage, ChatStreamDiagnostics } from "@/types/api";

export interface ChatErrorMessageMeta {
  errorReason?: string;
  retryable?: boolean;
  jobId?: string;
  requestId?: string;
  retryAfterMs?: number;
}

export interface ChatErrorPresentation {
  message: string;
  stage: ChatProcessStage;
  diagnostics: ChatStreamDiagnostics;
  messageMeta: ChatErrorMessageMeta;
}

function text(value: unknown) {
  return typeof value === "string" ? value.trim() : "";
}

function objectValue(value: unknown): Record<string, unknown> {
  return value && typeof value === "object" && !Array.isArray(value)
    ? value as Record<string, unknown>
    : {};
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

function optionalNumber(value: unknown): number | undefined {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : undefined;
}

function shortId(value: string | undefined) {
  return text(value).slice(0, 12);
}

function errorMessage(error: unknown, payload: Record<string, unknown>) {
  if (error instanceof Error && text(error.message)) return text(error.message);
  if (typeof error === "string" && text(error)) return text(error);
  for (const key of ["message", "error", "detail", "reason", "final_answer"]) {
    const value = text(payload[key]);
    if (value) return value;
  }
  return "聊天连接中断";
}

function failureLabel(reason: string, retryable: boolean | undefined) {
  if (reason === "timeout" || reason === "chat_job_poll_timeout") return "响应超时";
  if (reason === "expired" || reason === "chat_job_expired") return "任务已过期";
  if (reason === "model_unavailable") return "模型不可用";
  if (reason === "auth_expired") return "登录已过期";
  if (reason.startsWith("cloud_container")) return "云托管异常";
  return retryable ? "可重试失败" : "处理失败";
}

export function normalizeChatErrorMetadata(error: unknown): ChatErrorPresentation {
  const payload = objectValue(error);
  const reason = text(payload.reason || payload.code || payload.error_type || payload.streaming_degraded_reason);
  const retryable = optionalApiBoolean(payload.retryable);
  const jobId = text(payload.jobId || payload.job_id) || undefined;
  const requestId = text(payload.requestId || payload.request_id) || undefined;
  const clientRequestId = text(payload.clientRequestId || payload.client_request_id) || undefined;
  const callId = text(payload.callId || payload.call_id) || undefined;
  const retryAfterMs = optionalNumber(payload.retryAfterMs ?? payload.retry_after_ms);
  const normalizedReason = reason || "chat_stream_error";
  const label = failureLabel(normalizedReason, retryable);
  const diagnostics = [
    retryable === undefined ? "" : retryable ? "可重试" : "不可自动重试",
    normalizedReason ? `reason=${normalizedReason}` : "",
    retryAfterMs === undefined ? "" : `retry=${retryAfterMs}ms`,
    shortId(jobId) ? `job=${shortId(jobId)}` : "",
    shortId(requestId) ? `request=${shortId(requestId)}` : "",
    shortId(clientRequestId) ? `client=${shortId(clientRequestId)}` : "",
    shortId(callId) ? `call=${shortId(callId)}` : ""
  ].filter(Boolean).join(" · ");

  return {
    message: errorMessage(error, payload),
    stage: {
      key: "chat_error",
      label,
      detail: diagnostics || "聊天任务未能完成。",
      status: "failed"
    },
    diagnostics: {
      degradedReason: normalizedReason,
      detail: diagnostics || undefined,
      requestId,
      clientRequestId,
      callId,
      retryAfterMs
    },
    messageMeta: {
      errorReason: normalizedReason,
      retryable,
      jobId,
      requestId,
      retryAfterMs
    }
  };
}
