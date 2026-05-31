from __future__ import annotations

from collections.abc import Callable

from fastapi import APIRouter, BackgroundTasks, Body, Depends, HTTPException, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from fastapi.routing import APIRoute

from app.shared.admin_redaction import safe_admin_text
from app.application.admin.service import (
    get_admin_chat_async_job_detail,
    get_admin_dashboard,
    get_admin_graph_run_detail,
    get_admin_langsmith_health,
    get_admin_model_health,
    get_admin_notebook_status,
    get_admin_user_detail,
    create_admin_notebook,
    delete_admin_notebook,
    generate_admin_notebook_knowledge_base,
    list_admin_audit_logs,
    list_admin_chat_async_jobs,
    list_admin_graph_runs,
    list_admin_notebook_statuses,
    list_admin_node_runs,
    list_admin_tool_runs,
    list_admin_users,
    import_admin_practice_questions,
    re_evaluate_admin_mastery,
    rebuild_admin_notebook_knowledge_base,
    retire_admin_practice_question,
    retry_admin_chat_async_job,
    revoke_admin_user_refresh_tokens,
    run_admin_chat_async_job_retry,
    update_admin_model_config,
    update_admin_notebook,
    update_admin_user_status,
)
from app.application.errors import ApplicationError
from app.interfaces.api.admin.dependencies import require_admin, require_admin_permission
from app.interfaces.http_errors import to_http_exception
from app.shared.schemas.admin import (
    AdminAuditLogListResponse,
    AdminChatAsyncJobDetailResponse,
    AdminChatAsyncJobListResponse,
    AdminChatAsyncJobRetryResponse,
    AdminDashboardResponse,
    AdminGraphRunDetailResponse,
    AdminGraphRunListResponse,
    AdminLangSmithHealthResponse,
    AdminMasteryReevaluationRequest,
    AdminMasteryReevaluationResponse,
    AdminMeResponse,
    AdminModelHealthResponse,
    AdminModelConfigUpdateRequest,
    AdminModelConfigUpdateResponse,
    AdminNotebookDeleteResponse,
    AdminNotebookKnowledgeGenerateResponse,
    AdminNotebookKnowledgeStatus,
    AdminNotebookMutationRequest,
    AdminNotebookMutationResponse,
    AdminNotebookRebuildRequest,
    AdminNotebookRebuildResponse,
    AdminNotebookStatusListResponse,
    AdminNodeRunListResponse,
    AdminPermission,
    AdminPrincipal,
    AdminQuestionImportRequest,
    AdminQuestionImportResponse,
    AdminQuestionRetireResponse,
    AdminToolRunListResponse,
    AdminUserDetailResponse,
    AdminUserListResponse,
    AdminUserRefreshTokenRevokeResponse,
    AdminUserStatusUpdateRequest,
)


def _redacted_admin_validation_errors(errors: list[dict[str, object]]) -> list[dict[str, object]]:
    redacted: list[dict[str, object]] = []
    for error in errors:
        item = {
            "type": error.get("type", "validation_error"),
            "loc": error.get("loc", []),
            "msg": safe_admin_text(
                error.get("msg"),
                empty="Invalid admin request",
                unsafe="Invalid admin request",
                max_chars=200,
            ),
        }
        if "input" in error:
            item["input"] = "[redacted]"
        redacted.append(item)
    return redacted


class AdminRoute(APIRoute):
    def get_route_handler(self) -> Callable:
        original_route_handler = super().get_route_handler()

        async def custom_route_handler(request: Request):
            try:
                return await original_route_handler(request)
            except RequestValidationError as exc:
                return JSONResponse(
                    status_code=422,
                    content={"detail": _redacted_admin_validation_errors(exc.errors())},
                )

        return custom_route_handler


router = APIRouter(prefix="/admin", include_in_schema=False, route_class=AdminRoute)
require_admin_read = require_admin_permission(AdminPermission.ADMIN_READ)
require_user_write_admin = require_admin_permission(AdminPermission.USER_WRITE)
require_chat_job_write_admin = require_admin_permission(AdminPermission.CHAT_JOB_WRITE)
require_knowledge_base_write_admin = require_admin_permission(AdminPermission.KNOWLEDGE_BASE_WRITE)
require_question_write_admin = require_admin_permission(AdminPermission.QUESTION_WRITE)
require_mastery_write_admin = require_admin_permission(AdminPermission.MASTERY_WRITE)
require_model_config_write_admin = require_admin_permission(AdminPermission.MODEL_CONFIG_WRITE)
require_notebook_write_admin = require_admin_permission(AdminPermission.NOTEBOOK_WRITE)


async def reject_unexpected_admin_request_body(request: Request) -> None:
    body = await request.body()
    if body.strip():
        raise HTTPException(
            status_code=422,
            detail=[
                {
                    "type": "extra_forbidden",
                    "loc": ["body"],
                    "msg": "Request body is not allowed for this admin action",
                    "input": "[redacted]",
                }
            ],
        )


@router.get("/me", response_model=AdminMeResponse)
async def get_admin_me(
    principal: AdminPrincipal = Depends(require_admin),
) -> AdminMeResponse:
    return AdminMeResponse(**principal.model_dump())


@router.get("/dashboard", response_model=AdminDashboardResponse)
async def get_dashboard(
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminDashboardResponse:
    return get_admin_dashboard()


@router.get("/audit-logs", response_model=AdminAuditLogListResponse)
async def list_audit_logs(
    actor_user_id: str | None = Query(default=None, max_length=100),
    limit: int = Query(default=50, ge=1, le=200),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminAuditLogListResponse:
    return list_admin_audit_logs(actor_user_id=actor_user_id, limit=limit)


@router.get("/users", response_model=AdminUserListResponse)
async def list_users(
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
    status: str | None = Query(default=None),
    q: str | None = Query(default=None),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminUserListResponse:
    return list_admin_users(limit=limit, offset=offset, status=status, q=q)


@router.get("/users/{user_id}", response_model=AdminUserDetailResponse)
async def get_user_detail(
    user_id: str,
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminUserDetailResponse:
    try:
        return get_admin_user_detail(user_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/users/{user_id}/status", response_model=AdminUserDetailResponse)
async def update_user_status(
    user_id: str,
    admin: AdminPrincipal = Depends(require_user_write_admin),
    body: AdminUserStatusUpdateRequest = Body(...),
) -> AdminUserDetailResponse:
    try:
        return update_admin_user_status(actor=admin, user_id=user_id, status=body.status)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/users/{user_id}/refresh-tokens/revoke", response_model=AdminUserRefreshTokenRevokeResponse)
async def revoke_user_refresh_tokens(
    user_id: str,
    admin: AdminPrincipal = Depends(require_user_write_admin),
    _: None = Depends(reject_unexpected_admin_request_body),
) -> AdminUserRefreshTokenRevokeResponse:
    try:
        return revoke_admin_user_refresh_tokens(actor=admin, user_id=user_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.get("/chat-async-jobs", response_model=AdminChatAsyncJobListResponse)
async def list_chat_async_jobs(
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
    status: str | None = Query(default=None),
    user_id: str | None = Query(default=None),
    session_id: str | None = Query(default=None),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminChatAsyncJobListResponse:
    return list_admin_chat_async_jobs(
        limit=limit,
        offset=offset,
        status=status,
        user_id=user_id,
        session_id=session_id,
    )


@router.get("/chat-async-jobs/{job_id}", response_model=AdminChatAsyncJobDetailResponse)
async def get_chat_async_job_detail(
    job_id: str,
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminChatAsyncJobDetailResponse:
    try:
        return get_admin_chat_async_job_detail(job_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/chat-async-jobs/{job_id}/retry", response_model=AdminChatAsyncJobRetryResponse)
async def retry_chat_async_job(
    job_id: str,
    background_tasks: BackgroundTasks,
    admin: AdminPrincipal = Depends(require_chat_job_write_admin),
    _: None = Depends(reject_unexpected_admin_request_body),
) -> AdminChatAsyncJobRetryResponse:
    try:
        response = retry_admin_chat_async_job(actor=admin, job_id=job_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc
    background_tasks.add_task(run_admin_chat_async_job_retry, job_id=response.job_id)
    return response


@router.get("/graph-runs", response_model=AdminGraphRunListResponse)
async def list_graph_runs(
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
    status: str | None = Query(default=None),
    user_id: str | None = Query(default=None),
    graph_type: str | None = Query(default=None),
    session_id: str | None = Query(default=None),
    subject_id: str | None = Query(default=None),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminGraphRunListResponse:
    return list_admin_graph_runs(
        limit=limit,
        offset=offset,
        status=status,
        user_id=user_id,
        graph_type=graph_type,
        session_id=session_id,
        subject_id=subject_id,
    )


@router.get("/graph-runs/{graph_run_id}", response_model=AdminGraphRunDetailResponse)
async def get_graph_run_detail(
    graph_run_id: str,
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminGraphRunDetailResponse:
    try:
        return get_admin_graph_run_detail(graph_run_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.get("/graph-runs/{graph_run_id}/node-runs", response_model=AdminNodeRunListResponse)
async def get_graph_node_runs(
    graph_run_id: str,
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminNodeRunListResponse:
    try:
        return list_admin_node_runs(graph_run_id=graph_run_id, limit=limit, offset=offset)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.get("/graph-runs/{graph_run_id}/tool-runs", response_model=AdminToolRunListResponse)
async def get_graph_tool_runs(
    graph_run_id: str,
    limit: int = Query(default=50, ge=1, le=200),
    offset: int = Query(default=0, ge=0),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminToolRunListResponse:
    try:
        return list_admin_tool_runs(graph_run_id=graph_run_id, limit=limit, offset=offset)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.get("/system/model/health", response_model=AdminModelHealthResponse)
async def get_system_model_health(
    chat_model: str | None = Query(default=None),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminModelHealthResponse:
    return get_admin_model_health(chat_model)


@router.post("/system/model", response_model=AdminModelConfigUpdateResponse)
async def update_system_model_config(
    admin: AdminPrincipal = Depends(require_model_config_write_admin),
    body: AdminModelConfigUpdateRequest = Body(...),
) -> AdminModelConfigUpdateResponse:
    try:
        return update_admin_model_config(actor=admin, chat_model=body.chat_model)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.get("/system/langsmith/health", response_model=AdminLangSmithHealthResponse)
async def get_system_langsmith_health(
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminLangSmithHealthResponse:
    return get_admin_langsmith_health()


@router.get("/notebooks", response_model=AdminNotebookStatusListResponse)
async def list_notebook_statuses(
    user_id: str | None = Query(default=None),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminNotebookStatusListResponse:
    try:
        return list_admin_notebook_statuses(user_id=user_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/notebooks", response_model=AdminNotebookMutationResponse, status_code=201)
async def create_notebook_admin(
    admin: AdminPrincipal = Depends(require_notebook_write_admin),
    body: AdminNotebookMutationRequest = Body(...),
) -> AdminNotebookMutationResponse:
    try:
        return create_admin_notebook(
            actor=admin,
            name=body.name,
            icon=body.icon,
            description=body.description,
        )
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.put("/notebooks/{subject_id}", response_model=AdminNotebookMutationResponse)
async def update_notebook_admin(
    subject_id: str,
    admin: AdminPrincipal = Depends(require_notebook_write_admin),
    body: AdminNotebookMutationRequest = Body(...),
) -> AdminNotebookMutationResponse:
    try:
        return update_admin_notebook(
            actor=admin,
            subject_id=subject_id,
            name=body.name,
            icon=body.icon,
            description=body.description,
        )
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.delete("/notebooks/{subject_id}", response_model=AdminNotebookDeleteResponse)
async def delete_notebook_admin(
    subject_id: str,
    admin: AdminPrincipal = Depends(require_notebook_write_admin),
    _: None = Depends(reject_unexpected_admin_request_body),
) -> AdminNotebookDeleteResponse:
    try:
        return delete_admin_notebook(actor=admin, subject_id=subject_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.get("/notebooks/{subject_id}/knowledge/status", response_model=AdminNotebookKnowledgeStatus)
async def get_notebook_status(
    subject_id: str,
    user_id: str | None = Query(default=None),
    _: AdminPrincipal = Depends(require_admin_read),
) -> AdminNotebookKnowledgeStatus:
    try:
        return get_admin_notebook_status(subject_id, user_id=user_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/notebooks/{subject_id}/knowledge/generate", response_model=AdminNotebookKnowledgeGenerateResponse)
async def generate_notebook_knowledge_admin(
    subject_id: str,
    admin: AdminPrincipal = Depends(require_knowledge_base_write_admin),
    _: None = Depends(reject_unexpected_admin_request_body),
) -> AdminNotebookKnowledgeGenerateResponse:
    try:
        return generate_admin_notebook_knowledge_base(actor=admin, subject_id=subject_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/notebooks/{subject_id}/knowledge/rebuild", response_model=AdminNotebookRebuildResponse)
async def rebuild_notebook_knowledge(
    subject_id: str,
    admin: AdminPrincipal = Depends(require_knowledge_base_write_admin),
    body: AdminNotebookRebuildRequest = Body(...),
) -> AdminNotebookRebuildResponse:
    try:
        return rebuild_admin_notebook_knowledge_base(
            actor=admin,
            subject_id=subject_id,
            source=body.source,
        )
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/questions/import", response_model=AdminQuestionImportResponse)
async def import_questions(
    admin: AdminPrincipal = Depends(require_question_write_admin),
    body: AdminQuestionImportRequest = Body(...),
) -> AdminQuestionImportResponse:
    try:
        return import_admin_practice_questions(
            actor=admin,
            items=body.items,
            on_conflict=body.on_conflict,
            source_file=body.source_file,
        )
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/questions/{question_id}/retire", response_model=AdminQuestionRetireResponse)
async def retire_question(
    question_id: str,
    admin: AdminPrincipal = Depends(require_question_write_admin),
    _: None = Depends(reject_unexpected_admin_request_body),
) -> AdminQuestionRetireResponse:
    try:
        return retire_admin_practice_question(actor=admin, question_id=question_id)
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc


@router.post("/users/{user_id}/mastery/re-evaluate", response_model=AdminMasteryReevaluationResponse)
async def re_evaluate_user_mastery(
    user_id: str,
    admin: AdminPrincipal = Depends(require_mastery_write_admin),
    body: AdminMasteryReevaluationRequest = Body(...),
) -> AdminMasteryReevaluationResponse:
    try:
        return re_evaluate_admin_mastery(
            actor=admin,
            user_id=user_id,
            subject_id=body.subject_id,
        )
    except ApplicationError as exc:
        raise to_http_exception(exc) from exc
