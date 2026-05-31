from __future__ import annotations

import uuid
from typing import Any

from app.application.errors import NotFoundError, ProcessingError, ValidationError
from app.application.chat.service import run_chat_once_with_state
from app.infrastructure.db.repositories.chat_jobs import (
    get_chat_async_job_by_id,
    mark_chat_async_job_completed,
    mark_chat_async_job_failed,
    mark_chat_async_job_pending_for_retry,
)
from app.shared.schemas.contracts import ChatExecutionResult
from app.shared.schemas.subject import DEFAULT_SUBJECT_ID


def _retry_request_id(job_id: str) -> str:
    base = str(job_id or "chat-job")[:48]
    return f"{base}-retry-{uuid.uuid4().hex[:16]}"[:100]


def _payload_for_retry(job: dict[str, Any]) -> dict[str, Any]:
    payload = job.get("request_payload")
    if not isinstance(payload, dict):
        raise ValidationError("该 chat job 缺少可重试的请求 payload")
    question = str(payload.get("question") or "").strip()
    session_id = str(payload.get("session_id") or job.get("session_id") or "").strip()
    if not question:
        raise ValidationError("该 chat job 缺少可重试的问题内容")
    if not session_id:
        raise ValidationError("该 chat job 缺少可重试的会话 ID")
    return payload


def schedule_chat_async_job_retry(*, job_id: str) -> dict[str, Any]:
    normalized_job_id = str(job_id or "").strip()
    if not normalized_job_id:
        raise ValidationError("缺少 chat job ID")

    job = get_chat_async_job_by_id(normalized_job_id)
    if job is None:
        raise NotFoundError(f"chat_async_job '{normalized_job_id}' 不存在")
    if str(job.get("status") or "") != "failed":
        raise ValidationError("仅支持重试 failed 状态的 chat job")
    _payload_for_retry(job)

    request_id = _retry_request_id(normalized_job_id)
    updated = mark_chat_async_job_pending_for_retry(
        job_id=normalized_job_id,
        request_id=request_id,
        trace_id=request_id,
    )
    if updated is None:
        raise NotFoundError(f"chat_async_job '{normalized_job_id}' 不存在")
    return updated


def run_chat_async_job_retry(*, job_id: str) -> None:
    job = get_chat_async_job_by_id(job_id)
    if job is None:
        raise NotFoundError(f"chat_async_job '{job_id}' 不存在")
    payload = _payload_for_retry(job)
    request_id = str(job.get("request_id") or _retry_request_id(job_id))
    try:
        result, final_state = run_chat_once_with_state(
            user_id=str(job.get("user_id") or payload.get("user_id") or ""),
            session_id=str(payload.get("session_id") or job.get("session_id") or ""),
            question=str(payload.get("question") or ""),
            subject_id=str(payload.get("subject_id") or DEFAULT_SUBJECT_ID),
            thinking_mode=bool(payload.get("thinking_mode", False)),
            allow_web=bool(payload.get("allow_web", False)),
            source_policy=payload.get("source_policy"),
            client_request_id=payload.get("client_request_id"),
            request_id=request_id,
            model_name=payload.get("model_name"),
            prefetched_evidence=payload.get("prefetched_evidence"),
            max_repair_count=payload.get("max_repair_count"),
            persist=True,
        )
        mark_chat_async_job_completed(
            job_id=job_id,
            result=_chat_execution_result_to_job_result(
                result=result,
                final_state=final_state,
                job_id=job_id,
                request_id=request_id,
            ),
        )
    except Exception as exc:
        mark_chat_async_job_failed(job_id=job_id, error=_retry_error_payload(exc))


def _chat_execution_result_to_job_result(
    *,
    result: ChatExecutionResult,
    final_state: dict[str, Any],
    job_id: str,
    request_id: str,
) -> dict[str, Any]:
    return {
        "session_id": result.session_id,
        "question_type": result.question_type,
        "route": result.route,
        "final_answer": result.final_answer,
        "explanation": result.explanation.model_dump(),
        "quiz_items": [item.model_dump() for item in result.quiz_items],
        "quiz_request": result.quiz_request.model_dump() if result.quiz_request else None,
        "quiz_clarification": result.quiz_clarification.model_dump() if result.quiz_clarification else None,
        "memory": result.memory.model_dump(),
        "status": "completed",
        "job_id": job_id,
        "request_id": request_id,
        "execution_mode": str(final_state.get("execution_mode") or "") or None,
        "source_usage": str(final_state.get("source_usage") or "") or None,
    }


def _retry_error_payload(exc: Exception) -> dict[str, Any]:
    reason = _retry_error_reason(exc)
    if isinstance(exc, (NotFoundError, ValidationError, ProcessingError)):
        message = str(exc)
    elif reason == "timeout":
        message = "重试任务超时，请稍后再试"
    elif reason == "model_unavailable":
        message = "模型服务暂时不可用，请稍后再试"
    else:
        message = "重试任务失败，请稍后再试"
    return {
        "code": reason,
        "reason": reason,
        "message": message,
        "retryable": reason in {"timeout", "model_unavailable", "workflow_error"},
    }


def _retry_error_reason(exc: Exception) -> str:
    if isinstance(exc, NotFoundError):
        return "not_found"
    if isinstance(exc, ValidationError):
        return "invalid_retry_request"
    text = f"{exc.__class__.__name__} {str(exc)}".lower()
    if "timeout" in text or "timed out" in text or "超时" in text:
        return "timeout"
    if any(marker in text for marker in ("401", "403", "429", "model unavailable", "not available", "rate limit")):
        return "model_unavailable"
    return "workflow_error"
