from __future__ import annotations

from typing import Any

from app.infrastructure.db.repositories.admin_audit_logs import list_admin_audit_log_records, record_admin_audit_log
from app.infrastructure.db.repositories.admin_chat_jobs import (
    get_admin_chat_async_job_record,
    list_admin_chat_async_job_records,
)
from app.infrastructure.db.repositories.admin_dashboard import get_admin_dashboard_snapshot
from app.infrastructure.db.repositories.admin_graph_runs import (
    get_admin_graph_run_record,
    list_admin_graph_run_records,
    list_admin_node_run_records,
    list_admin_tool_run_records,
)
from app.infrastructure.db.repositories.admin_roles import get_admin_role_record
from app.infrastructure.db.repositories.admin_users import (
    get_admin_user_detail_record,
    list_admin_user_records,
)
from app.application.errors import NotFoundError, ValidationError
from app.application.notebooks.service import (
    create_managed_notebook,
    delete_managed_notebook,
    generate_managed_notebook_knowledge_base,
    get_knowledge_status,
    get_notebook,
    list_managed_notebooks,
    rebuild_notebook_knowledge_base,
    update_managed_notebook,
)
from app.application.model_config.service import get_langsmith_health_snapshot, get_model_health_snapshot, update_active_chat_model
from app.application.auth.service import set_user_account_status
from app.application.auth.service import revoke_user_refresh_tokens
from app.application.chat.jobs import run_chat_async_job_retry, schedule_chat_async_job_retry
from app.application.mastery.service import trigger_mastery_re_evaluation
from app.application.practice.service import import_practice_question_items, retire_practice_question_item
from app.shared.admin_redaction import (
    redact_admin_error_message,
    redact_admin_payload,
    safe_admin_endpoint,
    safe_admin_identifier,
    safe_admin_label,
    safe_admin_model_id,
    safe_admin_text,
)
from app.shared.schemas.admin import (
    AdminAuditLogListResponse,
    AdminAuditLogRecord,
    AdminChatAsyncJobDetailResponse,
    AdminChatAsyncJobListResponse,
    AdminChatAsyncJobRetryResponse,
    AdminDashboardResponse,
    AdminGraphRunDetailResponse,
    AdminGraphRunListResponse,
    AdminLangSmithHealthResponse,
    AdminMasteryReevaluationResponse,
    AdminModelHealthResponse,
    AdminModelConfigUpdateResponse,
    AdminNotebookDeleteResponse,
    AdminNotebookKnowledgeGenerateResponse,
    AdminNotebookKnowledgeStatus,
    AdminNotebookMutationResponse,
    AdminNotebookRebuildResponse,
    AdminNotebookStatusListResponse,
    AdminPermission,
    AdminPrincipal,
    AdminQuestionImportResponse,
    AdminQuestionRetireResponse,
    AdminNodeRunListResponse,
    AdminToolRunListResponse,
    AdminUserSummary,
    AdminUserDetailResponse,
    AdminUserListResponse,
    AdminUserRefreshTokenRevokeResponse,
)
from app.shared.schemas.contracts import AuthUserView


_ALL_PERMISSION_VALUES = [permission.value for permission in AdminPermission]
_KNOWN_PERMISSION_VALUES = set(_ALL_PERMISSION_VALUES)

ROLE_DEFAULT_PERMISSIONS: dict[str, list[str]] = {
    "super_admin": list(_ALL_PERMISSION_VALUES),
    "admin": [AdminPermission.ADMIN_READ.value],
    "ops_admin": [
        AdminPermission.ADMIN_READ.value,
        AdminPermission.MODEL_CONFIG_WRITE.value,
        AdminPermission.KNOWLEDGE_BASE_WRITE.value,
        AdminPermission.NOTEBOOK_WRITE.value,
        AdminPermission.QUESTION_WRITE.value,
        AdminPermission.MASTERY_WRITE.value,
    ],
    "support_admin": [AdminPermission.ADMIN_READ.value],
}

def _normalize_permissions(values: object | None) -> list[str]:
    if not isinstance(values, (list, tuple)):
        return []
    normalized: list[str] = []
    for item in values:
        value = str(item or "").strip()
        if value in _KNOWN_PERMISSION_VALUES and value not in normalized:
            normalized.append(value)
    return normalized


def _permissions_for_role(role: str, explicit_permissions: object | None) -> list[str]:
    defaults = ROLE_DEFAULT_PERMISSIONS.get(str(role or "").strip(), [])
    normalized_explicit_permissions = _normalize_permissions(explicit_permissions)
    return _normalize_permissions([*defaults, *normalized_explicit_permissions])


def _safe_admin_error_id(value: Any) -> str:
    return safe_admin_identifier(value, empty="unknown")


def _safe_admin_audit_event_payload(value: Any) -> dict[str, Any]:
    if not isinstance(value, dict):
        return {}
    redacted = redact_admin_payload(dict(value))
    if not isinstance(redacted, dict):
        return {}
    return redacted


def get_admin_principal(user: AuthUserView) -> AdminPrincipal | None:
    if str(user.status or "").strip().lower() != "active":
        return None

    role = get_admin_role_record(user.id)
    if role is None or not role.is_active:
        return None
    safe_role = safe_admin_label(role.role, empty="admin")
    return AdminPrincipal(
        user=AdminUserSummary(
            id=safe_admin_identifier(user.id),
            email=safe_admin_text(user.email),
            display_name=safe_admin_text(user.display_name),
            status=safe_admin_label(user.status),
        ),
        role=safe_role,
        permissions=_permissions_for_role(safe_role, role.permissions),
    )


def admin_has_permission(principal: AdminPrincipal, permission: AdminPermission | str) -> bool:
    required = permission.value if isinstance(permission, AdminPermission) else str(permission)
    permissions = set(_normalize_permissions(principal.permissions))
    return required in permissions


def record_admin_audit_event(
    *,
    actor: AdminPrincipal,
    action: str,
    target_type: str,
    target_id: str,
    payload: dict[str, Any] | None = None,
) -> AdminAuditLogRecord:
    actor_user_id = str(actor.user.id or "").strip()
    normalized_action = str(action or "").strip()
    normalized_target_type = str(target_type or "").strip()
    normalized_target_id = str(target_id or "").strip()
    if not actor_user_id:
        raise ValidationError("admin audit actor_user_id is required")
    if not normalized_action:
        raise ValidationError("admin audit action is required")
    if not normalized_target_type:
        raise ValidationError("admin audit target_type is required")
    if not normalized_target_id:
        raise ValidationError("admin audit target_id is required")
    return record_admin_audit_log(
        actor_user_id=actor_user_id,
        action=normalized_action,
        target_type=normalized_target_type,
        target_id=normalized_target_id,
        payload=_safe_admin_audit_event_payload(payload),
    )


def get_admin_dashboard() -> AdminDashboardResponse:
    return get_admin_dashboard_snapshot()


def list_admin_audit_logs(
    *,
    actor_user_id: str | None = None,
    limit: int = 50,
) -> AdminAuditLogListResponse:
    records = list_admin_audit_log_records(actor_user_id=actor_user_id, limit=limit)
    logs = [
        AdminAuditLogRecord(
            **record.model_dump(exclude={"payload"}),
            payload=redact_admin_payload(record.payload),
        )
        for record in records
    ]
    return AdminAuditLogListResponse(total=len(logs), logs=logs)


def list_admin_users(
    *,
    limit: int = 50,
    offset: int = 0,
    status: str | None = None,
    q: str | None = None,
) -> AdminUserListResponse:
    return list_admin_user_records(limit=limit, offset=offset, status=status, q=q)


def get_admin_user_detail(user_id: str) -> AdminUserDetailResponse:
    detail = get_admin_user_detail_record(user_id)
    if detail is None:
        raise NotFoundError(f"用户 '{_safe_admin_error_id(user_id)}' 不存在")
    return _sanitize_admin_user_detail_response(detail)


def _sanitize_admin_user_detail_response(detail: AdminUserDetailResponse) -> AdminUserDetailResponse:
    return detail.model_copy(
        update={
            "user": detail.user.model_copy(
                update={
                    "id": safe_admin_identifier(detail.user.id),
                    "status": safe_admin_label(detail.user.status),
                    "admin_role": safe_admin_label(detail.user.admin_role, empty=""),
                }
            )
        }
    )


def update_admin_user_status(
    *,
    actor: AdminPrincipal,
    user_id: str,
    status: str,
) -> AdminUserDetailResponse:
    record = set_user_account_status(user_id=user_id, status=status)
    safe_user_id = safe_admin_identifier(record.id)
    safe_status = safe_admin_label(record.status)
    record_admin_audit_event(
        actor=actor,
        action="user.update_status",
        target_type="user",
        target_id=safe_user_id,
        payload={"status": safe_status},
    )
    return _sanitize_admin_user_detail_response(get_admin_user_detail(record.id))


def revoke_admin_user_refresh_tokens(
    *,
    actor: AdminPrincipal,
    user_id: str,
) -> AdminUserRefreshTokenRevokeResponse:
    revoked_count = revoke_user_refresh_tokens(user_id=user_id)
    safe_user_id = safe_admin_identifier(user_id)
    record_admin_audit_event(
        actor=actor,
        action="user.revoke_refresh_tokens",
        target_type="user",
        target_id=safe_user_id,
        payload={"revoked_token_count": revoked_count},
    )
    return AdminUserRefreshTokenRevokeResponse(
        user_id=safe_user_id,
        revoked_token_count=revoked_count,
        message=f"已撤销 {revoked_count} 个 refresh token",
    )


def list_admin_chat_async_jobs(
    *,
    limit: int = 50,
    offset: int = 0,
    status: str | None = None,
    user_id: str | None = None,
    session_id: str | None = None,
) -> AdminChatAsyncJobListResponse:
    return list_admin_chat_async_job_records(
        limit=limit,
        offset=offset,
        status=status,
        user_id=user_id,
        session_id=session_id,
    )


def get_admin_chat_async_job_detail(job_id: str) -> AdminChatAsyncJobDetailResponse:
    detail = get_admin_chat_async_job_record(job_id)
    if detail is None:
        raise NotFoundError(f"chat_async_job '{_safe_admin_error_id(job_id)}' 不存在")
    return detail


def retry_admin_chat_async_job(
    *,
    actor: AdminPrincipal,
    job_id: str,
) -> AdminChatAsyncJobRetryResponse:
    job = schedule_chat_async_job_retry(job_id=job_id)
    retry_job_id = safe_admin_identifier(job.get("job_id") or job_id)
    retry_request_id = safe_admin_identifier(job.get("request_id"))
    retry_status = safe_admin_label(job.get("status"), empty="")
    record_admin_audit_event(
        actor=actor,
        action="chat_async_job.retry",
        target_type="chat_async_job",
        target_id=retry_job_id,
        payload={
            "status": retry_status,
            "retry_request_id": retry_request_id,
        },
    )
    return AdminChatAsyncJobRetryResponse(
        job_id=retry_job_id,
        status=retry_status,
        retry_request_id=retry_request_id,
        message="chat job 已重新排队执行",
    )


def run_admin_chat_async_job_retry(job_id: str) -> None:
    run_chat_async_job_retry(job_id)


def list_admin_graph_runs(
    *,
    limit: int = 50,
    offset: int = 0,
    status: str | None = None,
    user_id: str | None = None,
    graph_type: str | None = None,
    session_id: str | None = None,
    subject_id: str | None = None,
) -> AdminGraphRunListResponse:
    return list_admin_graph_run_records(
        limit=limit,
        offset=offset,
        status=status,
        user_id=user_id,
        graph_type=graph_type,
        session_id=session_id,
        subject_id=subject_id,
    )


def get_admin_graph_run_detail(graph_run_id: str) -> AdminGraphRunDetailResponse:
    detail = get_admin_graph_run_record(graph_run_id)
    if detail is None:
        raise NotFoundError(f"graph_run '{_safe_admin_error_id(graph_run_id)}' 不存在")
    return detail


def list_admin_node_runs(
    *,
    graph_run_id: str,
    limit: int = 50,
    offset: int = 0,
) -> AdminNodeRunListResponse:
    if get_admin_graph_run_record(graph_run_id) is None:
        raise NotFoundError(f"graph_run '{_safe_admin_error_id(graph_run_id)}' 不存在")
    return list_admin_node_run_records(graph_run_id=graph_run_id, limit=limit, offset=offset)


def list_admin_tool_runs(
    *,
    graph_run_id: str,
    limit: int = 50,
    offset: int = 0,
) -> AdminToolRunListResponse:
    if get_admin_graph_run_record(graph_run_id) is None:
        raise NotFoundError(f"graph_run '{_safe_admin_error_id(graph_run_id)}' 不存在")
    return list_admin_tool_run_records(graph_run_id=graph_run_id, limit=limit, offset=offset)


def get_admin_model_health(chat_model: str | None = None) -> AdminModelHealthResponse:
    health = get_model_health_snapshot(chat_model)
    return AdminModelHealthResponse(
        chat_model=safe_admin_model_id(health.chat_model),
        chat_model_ok=health.chat_model_ok,
        chat_model_error=redact_admin_error_message(health.chat_model_error),
        model_switching_enabled=health.model_switching_enabled,
        model_switching_status=safe_admin_label(health.model_switching_status),
        supports_tool_calling=health.supports_tool_calling,
        supports_structured_output=health.supports_structured_output,
    )


def update_admin_model_config(*, actor: AdminPrincipal, chat_model: str) -> AdminModelConfigUpdateResponse:
    config = update_active_chat_model(chat_model)
    safe_current_model = safe_admin_model_id(config.current_model)
    safe_switching_status = safe_admin_label(config.model_switching_status)
    record_admin_audit_event(
        actor=actor,
        action="model_config.update_chat_model",
        target_type="model_config",
        target_id="chat_model",
        payload={
            "chat_model": safe_current_model,
            "model_switching_enabled": config.model_switching_enabled,
            "model_switching_status": safe_switching_status,
        },
    )
    return AdminModelConfigUpdateResponse(
        current_model=safe_current_model,
        model_switching_enabled=config.model_switching_enabled,
        model_switching_status=safe_switching_status,
        locked_model=safe_admin_model_id(config.locked_model),
        message="模型配置已更新",
    )


def get_admin_langsmith_health() -> AdminLangSmithHealthResponse:
    health = get_langsmith_health_snapshot()
    raw_error_type = health.get("error_type")
    return AdminLangSmithHealthResponse(
        status=safe_admin_label(health.get("status")),
        enabled=bool(health.get("enabled")),
        project=safe_admin_text(health.get("project")),
        endpoint=safe_admin_endpoint(health.get("endpoint")),
        has_api_key=bool(health.get("has_api_key")),
        sdk_available=bool(health.get("sdk_available")),
        client_ready=bool(health.get("client_ready")),
        langchain_tracing_v2=bool(health.get("langchain_tracing_v2")),
        langchain_project=safe_admin_text(health.get("langchain_project")),
        langchain_endpoint=safe_admin_endpoint(health.get("langchain_endpoint")),
        host=safe_admin_endpoint(health.get("host"), empty="") or None,
        error_type=(safe_admin_label(raw_error_type, empty="") if raw_error_type else None),
    )


def _to_admin_notebook_status(notebook: Any, status: Any) -> AdminNotebookKnowledgeStatus:
    status_payload = status.model_dump()
    return AdminNotebookKnowledgeStatus(
        subject_id=safe_admin_identifier(status_payload.get("subject_id") or notebook.id),
        name=safe_admin_text(notebook.name),
        icon=safe_admin_text(notebook.icon),
        description=safe_admin_text(notebook.description, max_chars=500),
        created_at=notebook.created_at,
        collection_name=safe_admin_identifier(status_payload.get("collection_name")),
        doc_count=int(status_payload.get("doc_count") or 0),
        shared_doc_count=int(status_payload.get("shared_doc_count") or 0),
        personal_doc_count=int(status_payload.get("personal_doc_count") or 0),
        chapter_count=int(status_payload.get("chapter_count") or 0),
        exam_pattern_count=int(status_payload.get("exam_pattern_count") or 0),
        question_count=int(status_payload.get("question_count") or 0),
        url_count=int(status_payload.get("url_count") or 0),
        pdf_count=int(status_payload.get("pdf_count") or 0),
        personal_pdf_count=int(status_payload.get("personal_pdf_count") or 0),
        personal_url_count=int(status_payload.get("personal_url_count") or 0),
        personal_ready=bool(status_payload.get("personal_ready")),
        pgvector_ready=bool(status_payload.get("pgvector_ready")),
        embedding_ready=bool(status_payload.get("embedding_ready")),
        embedding_model_ready=bool(status_payload.get("embedding_model_ready")),
        embedding_model_error=redact_admin_error_message(status_payload.get("embedding_model_error")),
        schema_ready=bool(status_payload.get("schema_ready")),
        index_ready=bool(status_payload.get("index_ready")),
        schema_issues=_safe_admin_label_list(status_payload.get("schema_issues")),
        content_ready=bool(status_payload.get("content_ready")),
        coverage_score=int(status_payload.get("coverage_score") or 0),
        coverage_level=safe_admin_label(status_payload.get("coverage_level"), empty="empty"),
        missing_doc_types=_safe_admin_label_list(status_payload.get("missing_doc_types")),
        suggested_actions=_safe_admin_text_list(status_payload.get("suggested_actions")),
        retrieval_ready=bool(status_payload.get("retrieval_ready")),
    )


def _safe_admin_label_list(values: Any) -> list[str]:
    if not isinstance(values, (list, tuple)):
        return []
    labels: list[str] = []
    for value in values:
        label = safe_admin_label(value, empty="")
        if label and label not in labels:
            labels.append(label)
    return labels


def list_admin_notebook_statuses(*, user_id: str | None = None) -> AdminNotebookStatusListResponse:
    notebooks = list_managed_notebooks()
    statuses = [
        _to_admin_notebook_status(
            notebook,
            get_knowledge_status(notebook.id, user_id=user_id),
        )
        for notebook in notebooks
    ]
    return AdminNotebookStatusListResponse(total=len(statuses), notebooks=statuses)


def get_admin_notebook_status(subject_id: str, *, user_id: str | None = None) -> AdminNotebookKnowledgeStatus:
    notebook = get_notebook(subject_id)
    status = get_knowledge_status(subject_id, user_id=user_id)
    return _to_admin_notebook_status(notebook, status)


def create_admin_notebook(
    *,
    actor: AdminPrincipal,
    name: str,
    icon: str = "📚",
    description: str = "",
) -> AdminNotebookMutationResponse:
    notebook = create_managed_notebook(name=name, icon=icon, description=description)
    safe_notebook_id = safe_admin_identifier(notebook.id)
    record_admin_audit_event(
        actor=actor,
        action="notebook.create",
        target_type="notebook",
        target_id=safe_notebook_id,
        payload=_notebook_mutation_audit_payload(name=name, icon=icon, description=description),
    )
    return AdminNotebookMutationResponse(
        subject_id=safe_notebook_id,
        name=safe_admin_text(notebook.name),
        icon=safe_admin_text(notebook.icon),
        description=safe_admin_text(notebook.description, max_chars=500),
        message="notebook 已创建",
    )


def update_admin_notebook(
    *,
    actor: AdminPrincipal,
    subject_id: str,
    name: str,
    icon: str = "📚",
    description: str = "",
) -> AdminNotebookMutationResponse:
    notebook = update_managed_notebook(subject_id=subject_id, name=name, icon=icon, description=description)
    safe_subject_id = safe_admin_identifier(subject_id)
    safe_notebook_id = safe_admin_identifier(notebook.id)
    record_admin_audit_event(
        actor=actor,
        action="notebook.update",
        target_type="notebook",
        target_id=safe_subject_id,
        payload=_notebook_mutation_audit_payload(name=name, icon=icon, description=description),
    )
    return AdminNotebookMutationResponse(
        subject_id=safe_notebook_id,
        name=safe_admin_text(notebook.name),
        icon=safe_admin_text(notebook.icon),
        description=safe_admin_text(notebook.description, max_chars=500),
        message="notebook 已更新",
    )


def _notebook_mutation_audit_payload(*, name: str, icon: str, description: str) -> dict[str, Any]:
    return {
        "name_chars": len(str(name or "")),
        "description_chars": len(str(description or "")),
        "has_icon": bool(str(icon or "").strip()),
    }


def _safe_admin_text_list(values: Any) -> list[str]:
    if not isinstance(values, (list, tuple)):
        return []
    return [safe_admin_text(value) for value in values]


def delete_admin_notebook(*, actor: AdminPrincipal, subject_id: str) -> AdminNotebookDeleteResponse:
    result = delete_managed_notebook(subject_id)
    safe_subject_id = safe_admin_identifier(subject_id)
    record_admin_audit_event(
        actor=actor,
        action="notebook.delete",
        target_type="notebook",
        target_id=safe_subject_id,
        payload={},
    )
    return AdminNotebookDeleteResponse(
        subject_id=safe_subject_id,
        deleted=True,
        message=safe_admin_text(result.message),
    )


def generate_admin_notebook_knowledge_base(
    *,
    actor: AdminPrincipal,
    subject_id: str,
) -> AdminNotebookKnowledgeGenerateResponse:
    result = generate_managed_notebook_knowledge_base(subject_id)
    safe_subject_id = safe_admin_identifier(result.subject_id)
    record_admin_audit_event(
        actor=actor,
        action="knowledge_base.generate",
        target_type="notebook",
        target_id=safe_subject_id,
        payload={"subject_id": safe_subject_id},
    )
    return AdminNotebookKnowledgeGenerateResponse(
        subject_id=safe_subject_id,
        subject_name=safe_admin_text(result.subject_name),
        chapters=result.chapters,
        total_chunks=result.total_chunks,
        chapter_titles=_safe_admin_text_list(result.chapter_titles),
        message=safe_admin_text(result.message),
    )


def rebuild_admin_notebook_knowledge_base(
    *,
    actor: AdminPrincipal,
    subject_id: str,
    source: str = "builtin_seed",
) -> AdminNotebookRebuildResponse:
    normalized_source = str(source or "builtin_seed").strip() or "builtin_seed"
    if normalized_source != "builtin_seed":
        raise ValidationError("当前仅支持使用 builtin_seed 重建 notebook 知识库")

    result = rebuild_notebook_knowledge_base(subject_id)
    safe_subject_id = safe_admin_identifier(result.subject_id)
    safe_source = safe_admin_label(normalized_source, empty="builtin_seed")
    record_admin_audit_event(
        actor=actor,
        action="knowledge_base.rebuild",
        target_type="notebook",
        target_id=safe_subject_id,
        payload={
            "source": safe_source,
            "chapters": result.chapters,
            "total_chunks": result.total_chunks,
        },
    )
    return AdminNotebookRebuildResponse(
        subject_id=safe_subject_id,
        subject_name=safe_admin_text(result.subject_name),
        rebuild_source=safe_source,
        chapters=result.chapters,
        total_chunks=result.total_chunks,
        chapter_titles=_safe_admin_text_list(result.chapter_titles),
        message=safe_admin_text(result.message),
    )


def import_admin_practice_questions(
    *,
    actor: AdminPrincipal,
    items: list[dict[str, Any]],
    on_conflict: str = "skip",
    source_file: str = "",
) -> AdminQuestionImportResponse:
    result = import_practice_question_items(
        raw_items=items,
        on_conflict=on_conflict,
        source_file=source_file,
    )
    source_file_label = safe_admin_label(source_file, empty="inline")
    on_conflict_label = safe_admin_label(on_conflict, empty="skip")
    record_admin_audit_event(
        actor=actor,
        action="question.import",
        target_type="practice_question",
        target_id=source_file_label,
        payload={
            "source_file": source_file_label,
            "on_conflict": on_conflict_label,
            "total": result.total,
            "inserted": result.inserted,
            "updated": result.updated,
            "skipped": result.skipped,
        },
    )
    return AdminQuestionImportResponse(
        total=result.total,
        inserted=result.inserted,
        updated=result.updated,
        skipped=result.skipped,
        message="题目导入完成",
    )


def retire_admin_practice_question(
    *,
    actor: AdminPrincipal,
    question_id: str,
) -> AdminQuestionRetireResponse:
    retired_question_id = retire_practice_question_item(question_id)
    safe_question_id = safe_admin_identifier(retired_question_id)
    record_admin_audit_event(
        actor=actor,
        action="question.retire",
        target_type="practice_question",
        target_id=safe_question_id,
        payload={},
    )
    return AdminQuestionRetireResponse(
        question_id=safe_question_id,
        retired=True,
        message="题目已下架",
    )


def re_evaluate_admin_mastery(
    *,
    actor: AdminPrincipal,
    user_id: str,
    subject_id: str | None = None,
) -> AdminMasteryReevaluationResponse:
    result = trigger_mastery_re_evaluation(user_id=user_id, subject_id=subject_id)
    safe_user_id = safe_admin_identifier(result.user_id)
    safe_subject_id = safe_admin_identifier(result.subject_id)
    safe_run_id = safe_admin_identifier(result.run_id)
    record_admin_audit_event(
        actor=actor,
        action="mastery.re_evaluate",
        target_type="user",
        target_id=safe_user_id,
        payload={
            "subject_id": safe_subject_id,
            "run_id": safe_run_id,
            "updated_count": result.updated_count,
            "snapshot_count": result.snapshot_count,
            "consumed_signal_count": result.consumed_signal_count,
            "warning_count": result.warning_count,
        },
    )
    return AdminMasteryReevaluationResponse(
        user_id=safe_user_id,
        subject_id=safe_subject_id,
        run_id=safe_run_id,
        updated_count=result.updated_count,
        snapshot_count=result.snapshot_count,
        consumed_signal_count=result.consumed_signal_count,
        warning_count=result.warning_count,
        message="掌握度重评估已触发",
    )
