from __future__ import annotations

from typing import Any

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.infrastructure.db.database import session_scope
from app.infrastructure.db.models import (
    ChatAsyncJobModel,
    GraphRunModel,
    NodeRunModel,
    SubjectModel,
    ToolRunModel,
    UserModel,
)
from app.infrastructure.db.repositories._shared import to_iso8601, utcnow
from app.shared.admin_redaction import safe_admin_label
from app.shared.schemas.admin import AdminDashboardResponse, AdminResourceSummary


def _count_total(session: Session, model: Any) -> int:
    return int(session.scalar(select(func.count()).select_from(model)) or 0)


def _count_by_status(session: Session, model: Any, status_column: Any) -> dict[str, int]:
    rows = session.execute(
        select(status_column, func.count())
        .select_from(model)
        .group_by(status_column)
    ).all()
    by_status: dict[str, int] = {}
    for status, count in rows:
        label = safe_admin_label(status)
        by_status[label] = by_status.get(label, 0) + int(count or 0)
    return by_status


def _resource_summary(
    session: Session,
    model: Any,
    status_column: Any | None = None,
) -> AdminResourceSummary:
    return AdminResourceSummary(
        total=_count_total(session, model),
        by_status=_count_by_status(session, model, status_column) if status_column is not None else {},
    )


def get_admin_dashboard_snapshot() -> AdminDashboardResponse:
    with session_scope() as session:
        return AdminDashboardResponse(
            generated_at=to_iso8601(utcnow()),
            users=_resource_summary(session, UserModel, UserModel.status),
            notebooks=_resource_summary(session, SubjectModel),
            chat_async_jobs=_resource_summary(session, ChatAsyncJobModel, ChatAsyncJobModel.status),
            graph_runs=_resource_summary(session, GraphRunModel, GraphRunModel.status),
            node_runs=_resource_summary(session, NodeRunModel, NodeRunModel.status),
            tool_runs=_resource_summary(session, ToolRunModel, ToolRunModel.status),
        )
