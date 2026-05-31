from __future__ import annotations

from typing import Any

from sqlalchemy import func, select

from app.infrastructure.db.database import session_scope
from app.infrastructure.db.models import GraphRunModel, NodeRunModel, ToolRunModel
from app.infrastructure.db.repositories._shared import to_iso8601
from app.shared.admin_redaction import safe_admin_identifier, safe_admin_label, safe_admin_payload_keys
from app.shared.schemas.admin import (
    AdminGraphRunDetailResponse,
    AdminGraphRunListItem,
    AdminGraphRunListResponse,
    AdminNodeRunListItem,
    AdminNodeRunListResponse,
    AdminToolRunListItem,
    AdminToolRunListResponse,
)


def _bounded_limit(limit: int) -> int:
    return max(1, min(int(limit or 50), 200))


def _bounded_offset(offset: int) -> int:
    return max(0, int(offset or 0))


def _normalize_filter(value: str | None) -> str:
    return str(value or "").strip()


def _safe_json_list_count(value: Any) -> int:
    if not isinstance(value, (list, tuple)):
        return 0
    return len(value)


def _graph_run_statement(
    *,
    status: str | None = None,
    user_id: str | None = None,
    graph_type: str | None = None,
    session_id: str | None = None,
    subject_id: str | None = None,
) -> Any:
    statement = select(GraphRunModel)
    normalized_status = _normalize_filter(status)
    if normalized_status:
        statement = statement.where(GraphRunModel.status == normalized_status)
    normalized_user_id = _normalize_filter(user_id)
    if normalized_user_id:
        statement = statement.where(GraphRunModel.user_id == normalized_user_id)
    normalized_graph_type = _normalize_filter(graph_type)
    if normalized_graph_type:
        statement = statement.where(GraphRunModel.graph_type == normalized_graph_type)
    normalized_session_id = _normalize_filter(session_id)
    if normalized_session_id:
        statement = statement.where(GraphRunModel.session_id == normalized_session_id)
    normalized_subject_id = _normalize_filter(subject_id)
    if normalized_subject_id:
        statement = statement.where(GraphRunModel.subject_id == normalized_subject_id)
    return statement


def _count_node_runs(session: Any, graph_run_id: str) -> int:
    return int(
        session.scalar(
            select(func.count())
            .select_from(NodeRunModel)
            .where(NodeRunModel.graph_run_id == graph_run_id)
        )
        or 0
    )


def _count_tool_runs(session: Any, graph_run_id: str) -> int:
    return int(
        session.scalar(
            select(func.count())
            .select_from(ToolRunModel)
            .where(ToolRunModel.graph_run_id == graph_run_id)
        )
        or 0
    )


def _serialize_graph_run(session: Any, row: GraphRunModel) -> AdminGraphRunListItem:
    return AdminGraphRunListItem(
        id=safe_admin_identifier(row.id),
        graph_type=safe_admin_label(row.graph_type, empty=""),
        graph_version=safe_admin_identifier(row.graph_version),
        run_name=safe_admin_label(row.run_name, empty=""),
        status=safe_admin_label(row.status),
        user_id=safe_admin_identifier(row.user_id),
        session_id=safe_admin_identifier(row.session_id),
        thread_id=safe_admin_identifier(row.thread_id),
        subject_id=safe_admin_identifier(row.subject_id),
        notebook_id=safe_admin_identifier(row.notebook_id),
        source_policy=safe_admin_label(row.source_policy, empty=""),
        request_mode=safe_admin_label(row.request_mode, empty=""),
        has_langsmith_run=bool(row.langsmith_run_id),
        sampled=bool(row.sampled),
        has_metadata=bool(row.metadata_json),
        has_inputs_summary=bool(row.inputs_summary),
        has_outputs_summary=bool(row.outputs_summary),
        error_type=safe_admin_label(row.error_type, empty=""),
        latency_ms=int(row.latency_ms or 0),
        node_run_count=_count_node_runs(session, row.id),
        tool_run_count=_count_tool_runs(session, row.id),
        started_at=to_iso8601(row.started_at),
        ended_at=to_iso8601(row.ended_at),
        created_at=to_iso8601(row.created_at),
    )


def _serialize_node_run(row: NodeRunModel) -> AdminNodeRunListItem:
    return AdminNodeRunListItem(
        id=safe_admin_identifier(row.id),
        graph_run_id=safe_admin_identifier(row.graph_run_id),
        node_name=safe_admin_label(row.node_name, empty=""),
        status=safe_admin_label(row.status),
        has_input_summary=bool(row.input_summary),
        has_output_summary=bool(row.output_summary),
        error_type=safe_admin_label(row.error_type, empty=""),
        latency_ms=int(row.latency_ms or 0),
        started_at=to_iso8601(row.started_at),
        ended_at=to_iso8601(row.ended_at),
    )


def _serialize_tool_run(row: ToolRunModel) -> AdminToolRunListItem:
    return AdminToolRunListItem(
        id=safe_admin_identifier(row.id),
        graph_run_id=safe_admin_identifier(row.graph_run_id),
        tool_id=safe_admin_label(row.tool_id, empty=""),
        provider=safe_admin_label(row.provider, empty=""),
        capability=safe_admin_label(row.capability, empty=""),
        status=safe_admin_label(row.status),
        has_input_summary=bool(row.input_summary),
        has_output_summary=bool(row.output_summary),
        evidence_ref_count=_safe_json_list_count(row.evidence_refs),
        latency_ms=int(row.latency_ms or 0),
        error_type=safe_admin_label(row.error_type, empty=""),
        created_at=to_iso8601(row.created_at),
    )


def list_admin_graph_run_records(
    *,
    limit: int = 50,
    offset: int = 0,
    status: str | None = None,
    user_id: str | None = None,
    graph_type: str | None = None,
    session_id: str | None = None,
    subject_id: str | None = None,
) -> AdminGraphRunListResponse:
    capped_limit = _bounded_limit(limit)
    capped_offset = _bounded_offset(offset)
    with session_scope() as session:
        filtered = _graph_run_statement(
            status=status,
            user_id=user_id,
            graph_type=graph_type,
            session_id=session_id,
            subject_id=subject_id,
        ).subquery()
        total = int(session.scalar(select(func.count()).select_from(filtered)) or 0)
        rows = session.scalars(
            _graph_run_statement(
                status=status,
                user_id=user_id,
                graph_type=graph_type,
                session_id=session_id,
                subject_id=subject_id,
            )
            .order_by(GraphRunModel.created_at.desc(), GraphRunModel.id.asc())
            .limit(capped_limit)
            .offset(capped_offset)
        ).all()
        return AdminGraphRunListResponse(
            total=total,
            limit=capped_limit,
            offset=capped_offset,
            graph_runs=[_serialize_graph_run(session, row) for row in rows],
        )


def get_admin_graph_run_record(graph_run_id: str) -> AdminGraphRunDetailResponse | None:
    normalized_graph_run_id = str(graph_run_id or "").strip()
    if not normalized_graph_run_id:
        return None
    with session_scope() as session:
        row = session.get(GraphRunModel, normalized_graph_run_id)
        if row is None:
            return None
        return AdminGraphRunDetailResponse(
            graph_run=_serialize_graph_run(session, row),
            metadata_keys=safe_admin_payload_keys(row.metadata_json),
            inputs_summary_keys=safe_admin_payload_keys(row.inputs_summary),
            outputs_summary_keys=safe_admin_payload_keys(row.outputs_summary),
        )


def list_admin_node_run_records(
    *,
    graph_run_id: str,
    limit: int = 50,
    offset: int = 0,
) -> AdminNodeRunListResponse:
    capped_limit = _bounded_limit(limit)
    capped_offset = _bounded_offset(offset)
    with session_scope() as session:
        total = int(
            session.scalar(
                select(func.count())
                .select_from(NodeRunModel)
                .where(NodeRunModel.graph_run_id == graph_run_id)
            )
            or 0
        )
        rows = session.scalars(
            select(NodeRunModel)
            .where(NodeRunModel.graph_run_id == graph_run_id)
            .order_by(NodeRunModel.started_at.asc(), NodeRunModel.id.asc())
            .limit(capped_limit)
            .offset(capped_offset)
        ).all()
        return AdminNodeRunListResponse(
            total=total,
            limit=capped_limit,
            offset=capped_offset,
            node_runs=[_serialize_node_run(row) for row in rows],
        )


def list_admin_tool_run_records(
    *,
    graph_run_id: str,
    limit: int = 50,
    offset: int = 0,
) -> AdminToolRunListResponse:
    capped_limit = _bounded_limit(limit)
    capped_offset = _bounded_offset(offset)
    with session_scope() as session:
        total = int(
            session.scalar(
                select(func.count())
                .select_from(ToolRunModel)
                .where(ToolRunModel.graph_run_id == graph_run_id)
            )
            or 0
        )
        rows = session.scalars(
            select(ToolRunModel)
            .where(ToolRunModel.graph_run_id == graph_run_id)
            .order_by(ToolRunModel.created_at.asc(), ToolRunModel.id.asc())
            .limit(capped_limit)
            .offset(capped_offset)
        ).all()
        return AdminToolRunListResponse(
            total=total,
            limit=capped_limit,
            offset=capped_offset,
            tool_runs=[_serialize_tool_run(row) for row in rows],
        )
