from __future__ import annotations

from typing import Any

from sqlalchemy import func, select

from app.infrastructure.db.database import session_scope
from app.infrastructure.db.models import ChatAsyncJobModel
from app.infrastructure.db.repositories._shared import to_iso8601
from app.shared.admin_redaction import (
    redact_admin_error_message,
    safe_admin_identifier,
    safe_admin_label,
    safe_admin_payload_keys,
)
from app.shared.schemas.admin import (
    AdminChatAsyncJobDetailResponse,
    AdminChatAsyncJobListItem,
    AdminChatAsyncJobListResponse,
)


def _bounded_limit(limit: int) -> int:
    return max(1, min(int(limit or 50), 200))


def _bounded_offset(offset: int) -> int:
    return max(0, int(offset or 0))


def _normalized_filter(value: str | None) -> str:
    return str(value or "").strip()


def _serialize_job(row: ChatAsyncJobModel) -> AdminChatAsyncJobListItem:
    return AdminChatAsyncJobListItem(
        job_id=safe_admin_identifier(row.job_id),
        user_id=safe_admin_identifier(row.user_id),
        session_id=safe_admin_identifier(row.session_id),
        conversation_id=safe_admin_identifier(row.conversation_id),
        client_request_id=safe_admin_identifier(row.client_request_id) if row.client_request_id is not None else None,
        request_id=safe_admin_identifier(row.request_id),
        trace_id=safe_admin_identifier(row.trace_id),
        status=safe_admin_label(row.status),
        route=safe_admin_label(row.route, empty=""),
        error_code=safe_admin_label(row.error_code, empty=""),
        error_message=redact_admin_error_message(row.error_message),
        has_request_payload=bool(row.request_payload),
        has_result=bool(row.result_json),
        has_error=bool(row.error_json or row.error_code or row.error_message),
        final_answer_chars=len(str(row.final_answer or "")),
        expires_at=to_iso8601(row.expires_at),
        created_at=to_iso8601(row.created_at),
        updated_at=to_iso8601(row.updated_at),
    )


def _job_statement(
    *,
    status: str | None = None,
    user_id: str | None = None,
    session_id: str | None = None,
) -> Any:
    statement = select(ChatAsyncJobModel)
    normalized_status = _normalized_filter(status)
    if normalized_status:
        statement = statement.where(ChatAsyncJobModel.status == normalized_status)
    normalized_user_id = _normalized_filter(user_id)
    if normalized_user_id:
        statement = statement.where(ChatAsyncJobModel.user_id == normalized_user_id)
    normalized_session_id = _normalized_filter(session_id)
    if normalized_session_id:
        statement = statement.where(ChatAsyncJobModel.session_id == normalized_session_id)
    return statement


def list_admin_chat_async_job_records(
    *,
    limit: int = 50,
    offset: int = 0,
    status: str | None = None,
    user_id: str | None = None,
    session_id: str | None = None,
) -> AdminChatAsyncJobListResponse:
    capped_limit = _bounded_limit(limit)
    capped_offset = _bounded_offset(offset)
    with session_scope() as session:
        filtered = _job_statement(status=status, user_id=user_id, session_id=session_id).subquery()
        total = int(session.scalar(select(func.count()).select_from(filtered)) or 0)
        rows = session.scalars(
            _job_statement(status=status, user_id=user_id, session_id=session_id)
            .order_by(ChatAsyncJobModel.created_at.desc(), ChatAsyncJobModel.job_id.asc())
            .limit(capped_limit)
            .offset(capped_offset)
        ).all()
        return AdminChatAsyncJobListResponse(
            total=total,
            limit=capped_limit,
            offset=capped_offset,
            jobs=[_serialize_job(row) for row in rows],
        )


def get_admin_chat_async_job_record(job_id: str) -> AdminChatAsyncJobDetailResponse | None:
    normalized_job_id = str(job_id or "").strip()
    if not normalized_job_id:
        return None
    with session_scope() as session:
        row = session.get(ChatAsyncJobModel, normalized_job_id)
        if row is None:
            return None
        return AdminChatAsyncJobDetailResponse(
            job=_serialize_job(row),
            request_payload_keys=safe_admin_payload_keys(row.request_payload),
            result_keys=safe_admin_payload_keys(row.result_json),
            error_keys=safe_admin_payload_keys(row.error_json),
        )
