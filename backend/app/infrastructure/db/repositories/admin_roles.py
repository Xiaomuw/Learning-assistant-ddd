from __future__ import annotations

from sqlalchemy import select

from app.infrastructure.db.database import session_scope
from app.infrastructure.db.models import AdminRoleModel
from app.infrastructure.db.repositories._shared import to_iso8601, utcnow
from app.shared.admin_redaction import safe_admin_label
from app.shared.schemas.admin import AdminPermission, AdminRoleRecord


_KNOWN_PERMISSION_VALUES = {permission.value for permission in AdminPermission}


def _normalize_permissions(permissions: object | None) -> list[str]:
    if not isinstance(permissions, (list, tuple)):
        return []
    normalized: list[str] = []
    for item in permissions:
        value = str(item or "").strip()
        if value in _KNOWN_PERMISSION_VALUES and value not in normalized:
            normalized.append(value)
    return normalized


def _serialize_admin_role(row: AdminRoleModel | None) -> AdminRoleRecord | None:
    if row is None:
        return None
    return AdminRoleRecord(
        user_id=row.user_id,
        role=safe_admin_label(row.role, empty="admin"),
        permissions=_normalize_permissions(row.permissions),
        is_active=bool(row.is_active),
        granted_by=row.granted_by or "",
        created_at=to_iso8601(row.created_at),
        updated_at=to_iso8601(row.updated_at),
    )


def get_admin_role_record(user_id: str) -> AdminRoleRecord | None:
    with session_scope() as session:
        row = session.get(AdminRoleModel, user_id)
        return _serialize_admin_role(row)


def upsert_admin_role_record(
    *,
    user_id: str,
    role: str = "admin",
    permissions: list[str] | tuple[str, ...] | None = None,
    is_active: bool = True,
    granted_by: str = "",
) -> AdminRoleRecord:
    normalized_user_id = str(user_id or "").strip()
    if not normalized_user_id:
        raise ValueError("admin role user_id cannot be empty")
    normalized_role = str(role or "admin").strip() or "admin"
    normalized_permissions = _normalize_permissions(permissions)

    with session_scope() as session:
        row = session.scalar(select(AdminRoleModel).where(AdminRoleModel.user_id == normalized_user_id))
        if row is None:
            row = AdminRoleModel(
                user_id=normalized_user_id,
                role=normalized_role,
                permissions=normalized_permissions,
                is_active=bool(is_active),
                granted_by=str(granted_by or "").strip(),
            )
            session.add(row)
        else:
            row.role = normalized_role
            row.permissions = normalized_permissions
            row.is_active = bool(is_active)
            row.granted_by = str(granted_by or "").strip()
            row.updated_at = utcnow()
        session.flush()
        record = _serialize_admin_role(row)
        if record is None:
            raise RuntimeError("admin role serialization failed")
        return record
