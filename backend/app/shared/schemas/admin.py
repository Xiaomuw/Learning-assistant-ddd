from __future__ import annotations

from enum import Enum
from typing import Any

from pydantic import BaseModel, ConfigDict, Field


class AdminBaseModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class AdminPermission(str, Enum):
    ADMIN_READ = "admin:read"
    CHAT_JOB_WRITE = "chat_job:write"
    MASTERY_WRITE = "mastery:write"
    MODEL_CONFIG_WRITE = "model_config:write"
    NOTEBOOK_WRITE = "notebook:write"
    KNOWLEDGE_BASE_WRITE = "knowledge_base:write"
    QUESTION_WRITE = "question:write"
    USER_WRITE = "user:write"


class AdminUserAccountStatus(str, Enum):
    ACTIVE = "active"
    DISABLED = "disabled"


class AdminUserSummary(AdminBaseModel):
    id: str
    email: str
    display_name: str = ""
    status: str = ""


class AdminRoleRecord(AdminBaseModel):
    user_id: str
    role: str
    permissions: list[str] = Field(default_factory=list)
    is_active: bool = True
    granted_by: str = ""
    created_at: str = ""
    updated_at: str = ""


class AdminPrincipal(AdminBaseModel):
    user: AdminUserSummary
    role: str
    permissions: list[str] = Field(default_factory=list)


class AdminMeResponse(AdminBaseModel):
    user: AdminUserSummary
    role: str
    permissions: list[str] = Field(default_factory=list)


class AdminAuditLogRecord(AdminBaseModel):
    id: str
    actor_user_id: str
    action: str
    target_type: str
    target_id: str = ""
    payload: dict[str, Any] = Field(default_factory=dict)
    created_at: str = ""


class AdminAuditLogListResponse(AdminBaseModel):
    total: int = 0
    logs: list[AdminAuditLogRecord] = Field(default_factory=list)


class AdminResourceSummary(AdminBaseModel):
    total: int = 0
    by_status: dict[str, int] = Field(default_factory=dict)


class AdminDashboardResponse(AdminBaseModel):
    generated_at: str
    users: AdminResourceSummary
    notebooks: AdminResourceSummary
    chat_async_jobs: AdminResourceSummary
    graph_runs: AdminResourceSummary
    node_runs: AdminResourceSummary
    tool_runs: AdminResourceSummary


class AdminUserListItem(AdminBaseModel):
    id: str
    email: str
    display_name: str = ""
    status: str = ""
    created_at: str = ""
    updated_at: str = ""
    last_login_at: str = ""
    is_admin: bool = False
    admin_role: str = ""


class AdminUserListResponse(AdminBaseModel):
    total: int = 0
    limit: int = 50
    offset: int = 0
    users: list[AdminUserListItem] = Field(default_factory=list)


class AdminUserProfileSummary(AdminBaseModel):
    display_name: str = ""
    agent_style_name: str = ""
    onboarding_completed: bool = False


class AdminUserDetailResponse(AdminBaseModel):
    user: AdminUserListItem
    profile: AdminUserProfileSummary
    active_refresh_token_count: int = 0
    chat_session_count: int = 0
    chat_async_jobs: AdminResourceSummary = Field(default_factory=AdminResourceSummary)


class AdminUserStatusUpdateRequest(AdminBaseModel):
    status: AdminUserAccountStatus


class AdminUserRefreshTokenRevokeResponse(AdminBaseModel):
    user_id: str
    revoked_token_count: int = 0
    message: str = ""


class AdminChatAsyncJobListItem(AdminBaseModel):
    job_id: str
    user_id: str
    session_id: str = ""
    conversation_id: str = ""
    client_request_id: str | None = None
    request_id: str = ""
    trace_id: str = ""
    status: str = ""
    route: str = ""
    error_code: str = ""
    error_message: str = ""
    has_request_payload: bool = False
    has_result: bool = False
    has_error: bool = False
    final_answer_chars: int = 0
    expires_at: str = ""
    created_at: str = ""
    updated_at: str = ""


class AdminChatAsyncJobListResponse(AdminBaseModel):
    total: int = 0
    limit: int = 50
    offset: int = 0
    jobs: list[AdminChatAsyncJobListItem] = Field(default_factory=list)


class AdminChatAsyncJobDetailResponse(AdminBaseModel):
    job: AdminChatAsyncJobListItem
    request_payload_keys: list[str] = Field(default_factory=list)
    result_keys: list[str] = Field(default_factory=list)
    error_keys: list[str] = Field(default_factory=list)


class AdminChatAsyncJobRetryResponse(AdminBaseModel):
    job_id: str
    status: str
    retry_request_id: str
    message: str = ""


class AdminGraphRunListItem(AdminBaseModel):
    id: str
    graph_type: str = ""
    graph_version: str = ""
    run_name: str = ""
    status: str = ""
    user_id: str = ""
    session_id: str = ""
    thread_id: str = ""
    subject_id: str = ""
    notebook_id: str = ""
    source_policy: str = ""
    request_mode: str = ""
    has_langsmith_run: bool = False
    sampled: bool = True
    has_metadata: bool = False
    has_inputs_summary: bool = False
    has_outputs_summary: bool = False
    error_type: str = ""
    latency_ms: int = 0
    node_run_count: int = 0
    tool_run_count: int = 0
    started_at: str = ""
    ended_at: str = ""
    created_at: str = ""


class AdminGraphRunListResponse(AdminBaseModel):
    total: int = 0
    limit: int = 50
    offset: int = 0
    graph_runs: list[AdminGraphRunListItem] = Field(default_factory=list)


class AdminGraphRunDetailResponse(AdminBaseModel):
    graph_run: AdminGraphRunListItem
    metadata_keys: list[str] = Field(default_factory=list)
    inputs_summary_keys: list[str] = Field(default_factory=list)
    outputs_summary_keys: list[str] = Field(default_factory=list)


class AdminNodeRunListItem(AdminBaseModel):
    id: str
    graph_run_id: str = ""
    node_name: str = ""
    status: str = ""
    has_input_summary: bool = False
    has_output_summary: bool = False
    error_type: str = ""
    latency_ms: int = 0
    started_at: str = ""
    ended_at: str = ""


class AdminNodeRunListResponse(AdminBaseModel):
    total: int = 0
    limit: int = 50
    offset: int = 0
    node_runs: list[AdminNodeRunListItem] = Field(default_factory=list)


class AdminToolRunListItem(AdminBaseModel):
    id: str
    graph_run_id: str = ""
    tool_id: str = ""
    provider: str = ""
    capability: str = ""
    status: str = ""
    has_input_summary: bool = False
    has_output_summary: bool = False
    evidence_ref_count: int = 0
    latency_ms: int = 0
    error_type: str = ""
    created_at: str = ""


class AdminToolRunListResponse(AdminBaseModel):
    total: int = 0
    limit: int = 50
    offset: int = 0
    tool_runs: list[AdminToolRunListItem] = Field(default_factory=list)


class AdminModelHealthResponse(AdminBaseModel):
    chat_model: str
    chat_model_ok: bool
    chat_model_error: str | None = None
    model_switching_enabled: bool = False
    model_switching_status: str = "development"
    supports_tool_calling: bool = True
    supports_structured_output: bool = True


class AdminModelConfigUpdateRequest(AdminBaseModel):
    chat_model: str = Field(min_length=1, max_length=160)


class AdminModelConfigUpdateResponse(AdminBaseModel):
    current_model: str
    model_switching_enabled: bool = False
    model_switching_status: str = "development"
    locked_model: str = ""
    message: str = ""


class AdminLangSmithHealthResponse(AdminBaseModel):
    status: str
    enabled: bool
    project: str
    endpoint: str
    has_api_key: bool
    sdk_available: bool
    client_ready: bool
    langchain_tracing_v2: bool
    langchain_project: str = ""
    langchain_endpoint: str = ""
    host: str | None = None
    error_type: str | None = None


class AdminNotebookKnowledgeStatus(AdminBaseModel):
    subject_id: str
    name: str = ""
    icon: str = ""
    description: str = ""
    created_at: str = ""
    collection_name: str = ""
    doc_count: int = 0
    shared_doc_count: int = 0
    personal_doc_count: int = 0
    chapter_count: int = 0
    exam_pattern_count: int = 0
    question_count: int = 0
    url_count: int = 0
    pdf_count: int = 0
    personal_pdf_count: int = 0
    personal_url_count: int = 0
    personal_ready: bool = False
    pgvector_ready: bool = False
    embedding_ready: bool = False
    embedding_model_ready: bool = False
    embedding_model_error: str = ""
    schema_ready: bool = False
    index_ready: bool = False
    schema_issues: list[str] = Field(default_factory=list)
    content_ready: bool = False
    coverage_score: int = 0
    coverage_level: str = "empty"
    missing_doc_types: list[str] = Field(default_factory=list)
    suggested_actions: list[str] = Field(default_factory=list)
    retrieval_ready: bool = False


class AdminNotebookStatusListResponse(AdminBaseModel):
    total: int = 0
    notebooks: list[AdminNotebookKnowledgeStatus] = Field(default_factory=list)


class AdminNotebookMutationRequest(AdminBaseModel):
    name: str = Field(min_length=1, max_length=100)
    icon: str = Field(default="📚", max_length=10)
    description: str = Field(default="", max_length=500)


class AdminNotebookMutationResponse(AdminBaseModel):
    subject_id: str
    name: str
    icon: str = ""
    description: str = ""
    message: str = ""


class AdminNotebookDeleteResponse(AdminBaseModel):
    subject_id: str
    deleted: bool = True
    message: str = ""


class AdminNotebookKnowledgeGenerateResponse(AdminBaseModel):
    subject_id: str
    subject_name: str
    chapters: int = 0
    total_chunks: int = 0
    chapter_titles: list[str] = Field(default_factory=list)
    message: str = ""


class AdminNotebookRebuildRequest(AdminBaseModel):
    source: str = Field(default="builtin_seed", max_length=40)


class AdminNotebookRebuildResponse(AdminBaseModel):
    subject_id: str
    subject_name: str
    rebuild_source: str = "builtin_seed"
    chapters: int = 0
    total_chunks: int = 0
    chapter_titles: list[str] = Field(default_factory=list)
    message: str = ""


class AdminQuestionImportRequest(AdminBaseModel):
    items: list[dict[str, Any]] = Field(default_factory=list)
    on_conflict: str = Field(default="skip", max_length=20)
    source_file: str = Field(default="", max_length=500)


class AdminQuestionImportResponse(AdminBaseModel):
    total: int = 0
    inserted: int = 0
    updated: int = 0
    skipped: int = 0
    message: str = ""


class AdminQuestionRetireResponse(AdminBaseModel):
    question_id: str
    retired: bool = False
    message: str = ""


class AdminMasteryReevaluationRequest(AdminBaseModel):
    subject_id: str | None = Field(default=None, max_length=64)


class AdminMasteryReevaluationResponse(AdminBaseModel):
    user_id: str
    subject_id: str | None = None
    run_id: str
    updated_count: int = 0
    snapshot_count: int = 0
    consumed_signal_count: int = 0
    warning_count: int = 0
    message: str = ""
