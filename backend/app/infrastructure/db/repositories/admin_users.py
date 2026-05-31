from __future__ import annotations

from typing import Any

from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session

from app.infrastructure.db.database import session_scope
from app.infrastructure.db.models import (
    AdminRoleModel,
    AuthRefreshTokenModel,
    ChatAsyncJobModel,
    ChatSessionModel,
    UserModel,
    UserProfileModel,
)
from app.infrastructure.db.repositories._shared import default_display_name, to_iso8601, utcnow
from app.shared.admin_redaction import safe_admin_identifier, safe_admin_label, safe_admin_text
from app.shared.schemas.admin import (
    AdminResourceSummary,
    AdminUserDetailResponse,
    AdminUserListItem,
    AdminUserListResponse,
    AdminUserProfileSummary,
)


def _bounded_limit(limit: int) -> int:
    return max(1, min(int(limit or 50), 200))


def _bounded_offset(offset: int) -> int:
    return max(0, int(offset or 0))


def _normalize_filter(value: str | None) -> str:
    return str(value or "").strip()


def _base_user_statement(*, status: str | None = None, q: str | None = None) -> Any:
    statement = select(UserModel)
    normalized_status = _normalize_filter(status)
    if normalized_status:
        statement = statement.where(UserModel.status == normalized_status)
    normalized_q = _normalize_filter(q)
    if normalized_q:
        pattern = f"%{normalized_q.lower()}%"
        statement = statement.where(
            or_(
                func.lower(UserModel.id).like(pattern),
                func.lower(UserModel.email).like(pattern),
            )
        )
    return statement


def _serialize_user_item(
    user: UserModel,
    profile: UserProfileModel | None,
    admin_role: AdminRoleModel | None,
) -> AdminUserListItem:
    return AdminUserListItem(
        id=safe_admin_identifier(user.id),
        email=safe_admin_text(user.email),
        display_name=safe_admin_text(profile.display_name if profile and profile.display_name else default_display_name(user.id)),
        status=safe_admin_label(user.status),
        created_at=to_iso8601(user.created_at),
        updated_at=to_iso8601(user.updated_at),
        last_login_at=to_iso8601(user.last_login_at),
        is_admin=bool(admin_role and admin_role.is_active),
        admin_role=(safe_admin_label(admin_role.role, empty="") if admin_role and admin_role.is_active else ""),
    )


def list_admin_user_records(
    *,
    limit: int = 50,
    offset: int = 0,
    status: str | None = None,
    q: str | None = None,
) -> AdminUserListResponse:
    capped_limit = _bounded_limit(limit)
    capped_offset = _bounded_offset(offset)
    with session_scope() as session:
        filtered = _base_user_statement(status=status, q=q).subquery()
        total = int(session.scalar(select(func.count()).select_from(filtered)) or 0)
        users = session.scalars(
            _base_user_statement(status=status, q=q)
            .order_by(UserModel.created_at.desc(), UserModel.id.asc())
            .limit(capped_limit)
            .offset(capped_offset)
        ).all()
        user_ids = [user.id for user in users]
        profiles = _profiles_by_user_id(session, user_ids)
        roles = _admin_roles_by_user_id(session, user_ids)
        return AdminUserListResponse(
            total=total,
            limit=capped_limit,
            offset=capped_offset,
            users=[
                _serialize_user_item(
                    user,
                    profiles.get(user.id),
                    roles.get(user.id),
                )
                for user in users
            ],
        )


def get_admin_user_detail_record(user_id: str) -> AdminUserDetailResponse | None:
    normalized_user_id = str(user_id or "").strip()
    if not normalized_user_id:
        return None

    with session_scope() as session:
        user = session.get(UserModel, normalized_user_id)
        if user is None:
            return None
        profile = session.get(UserProfileModel, normalized_user_id)
        role = session.get(AdminRoleModel, normalized_user_id)
        return AdminUserDetailResponse(
            user=_serialize_user_item(user, profile, role),
            profile=AdminUserProfileSummary(
                display_name=safe_admin_text(profile.display_name if profile and profile.display_name else default_display_name(user.id)),
                agent_style_name=safe_admin_text(profile.agent_style_name if profile else ""),
                onboarding_completed=bool(profile.onboarding_completed) if profile else False,
            ),
            active_refresh_token_count=_count_active_refresh_tokens(session, normalized_user_id),
            chat_session_count=_count_chat_sessions(session, normalized_user_id),
            chat_async_jobs=_chat_job_summary(session, normalized_user_id),
        )


def _profiles_by_user_id(session: Session, user_ids: list[str]) -> dict[str, UserProfileModel]:
    if not user_ids:
        return {}
    rows = session.scalars(
        select(UserProfileModel).where(UserProfileModel.user_id.in_(user_ids))
    ).all()
    return {row.user_id: row for row in rows}


def _admin_roles_by_user_id(session: Session, user_ids: list[str]) -> dict[str, AdminRoleModel]:
    if not user_ids:
        return {}
    rows = session.scalars(
        select(AdminRoleModel).where(AdminRoleModel.user_id.in_(user_ids))
    ).all()
    return {row.user_id: row for row in rows}


def _count_active_refresh_tokens(session: Session, user_id: str) -> int:
    now = utcnow()
    return int(
        session.scalar(
            select(func.count())
            .select_from(AuthRefreshTokenModel)
            .where(
                AuthRefreshTokenModel.user_id == user_id,
                AuthRefreshTokenModel.revoked_at.is_(None),
                AuthRefreshTokenModel.expires_at > now,
            )
        )
        or 0
    )


def _count_chat_sessions(session: Session, user_id: str) -> int:
    return int(
        session.scalar(
            select(func.count())
            .select_from(ChatSessionModel)
            .where(ChatSessionModel.user_id == user_id)
        )
        or 0
    )


def _chat_job_summary(session: Session, user_id: str) -> AdminResourceSummary:
    rows = session.execute(
        select(ChatAsyncJobModel.status, func.count())
        .select_from(ChatAsyncJobModel)
        .where(ChatAsyncJobModel.user_id == user_id)
        .group_by(ChatAsyncJobModel.status)
    ).all()
    by_status: dict[str, int] = {}
    for status, count in rows:
        label = safe_admin_label(status)
        by_status[label] = by_status.get(label, 0) + int(count or 0)
    return AdminResourceSummary(total=sum(by_status.values()), by_status=by_status)
