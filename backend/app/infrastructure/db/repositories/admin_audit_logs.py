from __future__ import annotations

import uuid
from collections.abc import Mapping
from typing import Any

from sqlalchemy import select

from app.infrastructure.db.database import session_scope
from app.infrastructure.db.models import AdminAuditLogModel
from app.infrastructure.db.repositories._shared import to_iso8601
from app.shared.admin_redaction import redact_admin_payload, safe_admin_identifier
from app.shared.schemas.admin import AdminAuditLogRecord


def _safe_admin_audit_payload(value: Any) -> dict[str, Any]:
    if not isinstance(value, Mapping):
        return {}
    redacted = redact_admin_payload(dict(value))
    if not isinstance(redacted, dict):
        return {}
    return redacted


def _serialize_admin_audit_log(row: AdminAuditLogModel | None) -> AdminAuditLogRecord | None:
    if row is None:
        return None
    return AdminAuditLogRecord(
        id=row.id,
        actor_user_id=safe_admin_identifier(row.actor_user_id),
        action=safe_admin_identifier(row.action),
        target_type=safe_admin_identifier(row.target_type),
        target_id=safe_admin_identifier(row.target_id),
        payload=_safe_admin_audit_payload(row.payload_json),
        created_at=to_iso8601(row.created_at),
    )


def record_admin_audit_log(
    *,
    actor_user_id: str,
    action: str,
    target_type: str,
    target_id: str,
    payload: dict[str, Any] | None = None,
) -> AdminAuditLogRecord:
    normalized_actor = str(actor_user_id or "").strip()
    normalized_action = str(action or "").strip()
    normalized_target_type = str(target_type or "").strip()
    normalized_target_id = str(target_id or "").strip()
    if not normalized_actor:
        raise ValueError("admin audit actor_user_id cannot be empty")
    if not normalized_action:
        raise ValueError("admin audit action cannot be empty")
    if not normalized_target_type:
        raise ValueError("admin audit target_type cannot be empty")
    if not normalized_target_id:
        raise ValueError("admin audit target_id cannot be empty")

    with session_scope() as session:
        row = AdminAuditLogModel(
            id=str(uuid.uuid4()),
            actor_user_id=safe_admin_identifier(normalized_actor),
            action=safe_admin_identifier(normalized_action),
            target_type=safe_admin_identifier(normalized_target_type),
            target_id=safe_admin_identifier(normalized_target_id),
            payload_json=_safe_admin_audit_payload(payload),
        )
        session.add(row)
        session.flush()
        record = _serialize_admin_audit_log(row)
        if record is None:
            raise RuntimeError("admin audit log serialization failed")
        return record


def list_admin_audit_log_records(
    *,
    actor_user_id: str | None = None,
    limit: int = 50,
) -> list[AdminAuditLogRecord]:
    capped_limit = max(1, min(int(limit), 200))
    with session_scope() as session:
        statement = select(AdminAuditLogModel)
        if actor_user_id:
            statement = statement.where(AdminAuditLogModel.actor_user_id == actor_user_id)
        rows = session.scalars(
            statement.order_by(
                AdminAuditLogModel.created_at.desc(),
                AdminAuditLogModel.id.desc(),
            ).limit(capped_limit)
        ).all()
        return [record for row in rows if (record := _serialize_admin_audit_log(row)) is not None]
