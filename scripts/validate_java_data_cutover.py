from __future__ import annotations

import re
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    full_path = ROOT / path
    if not full_path.exists():
        raise AssertionError(f"missing required Java data cutover file: {path}")
    return full_path.read_text(encoding="utf-8")


def normalize_sql(text: str) -> str:
    text = re.sub(r"--.*", " ", text)
    text = re.sub(r"\s+", " ", text)
    return text.lower()


def assert_contains(path: str, text: str, needle: str) -> None:
    if needle.lower() not in text.lower():
        raise AssertionError(f"{path} missing Java data cutover marker: {needle}")


def assert_not_contains(path: str, text: str, needle: str) -> None:
    if needle.lower() in text.lower():
        raise AssertionError(f"{path} must not contain Java data cutover marker: {needle}")


def assert_sql_markers(path: str, *needles: str) -> None:
    sql = normalize_sql(read(path))
    for needle in needles:
        if needle.lower() not in sql:
            raise AssertionError(f"{path} missing Java data cutover SQL marker: {needle}")


def assert_flyway_config(service: str, schema: str) -> None:
    path = f"java-services/{service}/src/main/resources/application.yml"
    text = read(path)
    for needle in (
        "flyway:",
        "enabled: true",
        f"default-schema: {schema}",
        "create-schemas: true",
        "ddl-auto: validate",
        f"default_schema: {schema}",
    ):
        assert_contains(path, text, needle)


def assert_docker_compose_cutover() -> None:
    base_compose = read("docker-compose.yml")
    assert_contains("docker-compose.yml", base_compose, 'max_connections=${POSTGRES_MAX_CONNECTIONS:-300}')
    for needle in (
        "JWT_SECRET_KEY=${JWT_SECRET_KEY:-local-compose-rollback-secret-20260529-keep-local-only}",
        "APP_ENV=${APP_ENV:-development}",
    ):
        assert_contains("docker-compose.yml", base_compose, needle)

    compose = read("docker-compose.java.yml")
    for service, env_name in (
        ("identity-service", "IDENTITY_DATABASE_URL"),
        ("knowledge-service", "KNOWLEDGE_DATABASE_URL"),
        ("conversation-service", "CONVERSATION_DATABASE_URL"),
        ("practice-service", "PRACTICE_DATABASE_URL"),
        ("mastery-service", "MASTERY_DATABASE_URL"),
        ("settings-service", "SETTINGS_DATABASE_URL"),
    ):
        assert_contains("docker-compose.java.yml", compose, service)
        assert_contains("docker-compose.java.yml", compose, env_name)
        assert_contains("docker-compose.java.yml", compose, "jdbc:postgresql://postgres:5432/${POSTGRES_DB")
    for needle in (
        "frontend:",
        "INTERNAL_API_BASE: http://gateway-service:8100/api",
        "INTERNAL_API_BASE=http://gateway-service:8100/api",
        "NEXT_PUBLIC_API_BASE=/api",
        "depends_on: !override",
        "rabbitmq:",
        "RABBITMQ_DEFAULT_USER: ${RABBITMQ_USER:-guest}",
        "RABBITMQ_DEFAULT_PASS: ${RABBITMQ_PASSWORD:-guest}",
        "AI_WORKER_SERVICE_URL: http://ai-worker:8201",
        "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE: ${JAVA_SERVICE_DB_POOL_MAX:-3}",
        "SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE: ${JAVA_SERVICE_DB_POOL_MIN_IDLE:-1}",
        "AI_WORKER_VECTOR_SEARCH_TIMEOUT_MS: ${AI_WORKER_VECTOR_SEARCH_TIMEOUT_MS:-1200}",
        "KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED: ${KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED:-false}",
        "KNOWLEDGE_EMBEDDING_REBUILD_ENABLED: ${KNOWLEDGE_EMBEDDING_REBUILD_ENABLED:-true}",
        "KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS: ${KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS:-30}",
        "KNOWLEDGE_EMBEDDING_REBUILD_LIMIT: ${KNOWLEDGE_EMBEDDING_REBUILD_LIMIT:-100}",
        "CHAT_SYNC_INLINE_BUDGET_SECONDS: ${CHAT_SYNC_INLINE_BUDGET_SECONDS:-5}",
        "CHAT_SYNC_POLL_RETRY_AFTER_MS: ${CHAT_SYNC_POLL_RETRY_AFTER_MS:-2000}",
        "CHAT_SYNC_JOB_TTL_SECONDS: ${CHAT_SYNC_JOB_TTL_SECONDS:-3600}",
        "CHAT_AI_TASK_DEADLINE_SECONDS: ${CHAT_AI_TASK_DEADLINE_SECONDS:-120}",
    ):
        assert_contains("docker-compose.java.yml", compose, needle)
    assert_not_contains("docker-compose.java.yml", compose, "AI_EXCHANGE:")

    env_example = read(".env.example")
    for needle in (
        "RABBITMQ_USER=learning_ai",
        "RABBITMQ_PASSWORD=replace-with-a-strong-rabbitmq-password",
        "POSTGRES_MAX_CONNECTIONS=300",
        "JAVA_SERVICE_DB_POOL_MAX=3",
        "JAVA_SERVICE_DB_POOL_MIN_IDLE=1",
        "AI_WORKER_VECTOR_SEARCH_TIMEOUT_MS=1200",
        "KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED=false",
        "KNOWLEDGE_EMBEDDING_REBUILD_ENABLED=true",
        "KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS=30",
        "KNOWLEDGE_EMBEDDING_REBUILD_LIMIT=100",
        "CHAT_SYNC_INLINE_BUDGET_SECONDS=5",
        "CHAT_SYNC_POLL_RETRY_AFTER_MS=2000",
        "CHAT_SYNC_JOB_TTL_SECONDS=3600",
        "CHAT_AI_TASK_DEADLINE_SECONDS=120",
        "MASTERY_EVALUATION_TRIGGER_BATCH_SIZE=50",
        "MASTERY_EVALUATION_MAX_EVENTS_PER_BATCH=50",
    ):
        assert_contains(".env.example", env_example, needle)

    local_vector_compose = read("docker-compose.java.local-vector.yml")
    for needle in (
        "EMBEDDING_PROVIDER: local",
        "LOCAL_EMBEDDING_MODEL: ${LOCAL_EMBEDDING_MODEL:-local-deterministic-embedding}",
        "LOCAL_EMBEDDING_DIMENSION: ${LOCAL_EMBEDDING_DIMENSION:-384}",
        "PGVECTOR_EMBEDDING_DIMENSION: ${LOCAL_EMBEDDING_DIMENSION:-384}",
        "KNOWLEDGE_EMBEDDING_REBUILD_INITIAL_DELAY_SECONDS: ${KNOWLEDGE_EMBEDDING_REBUILD_INITIAL_DELAY_SECONDS:-1}",
    ):
        assert_contains("docker-compose.java.local-vector.yml", local_vector_compose, needle)

    makefile = read("Makefile")
    for needle in (
        "BACKEND_PYTHON ?=",
        "BACKEND_CHECK_DATABASE_URL ?=",
        "BACKEND_CHECK_JWT_SECRET_KEY ?=",
        "BACKEND_CHECK_USE_LOCAL_DEFAULTS=true",
        "SMOKE_ROLLBACK_BASE_URL ?= http://127.0.0.1:8002",
        "smoke-rollback-backend:",
        "docker compose -f docker-compose.yml up -d --build postgres backend",
        "smoke-java-compose-frontend:",
        "python3 scripts/smoke_java_compose_frontend.py",
        "smoke-java-stack-compose:",
        "docker compose -f docker-compose.yml -f docker-compose.java.yml up -d --build postgres rabbitmq",
        "smoke-java-cutover-compose: smoke-java-stack-compose smoke-frontend-cutover",
        "smoke-java-cutover-compose-with-rollback: smoke-java-cutover-compose smoke-rollback-backend",
        "smoke-java-stack-local-vector",
        "smoke-java-cutover-local: smoke-java-stack-local-vector smoke-frontend-cutover",
        "smoke-java-cutover-with-rollback: smoke-java-cutover-local smoke-rollback-backend",
        "docker compose -f docker-compose.yml -f docker-compose.java.yml -f docker-compose.java.local-vector.yml config --quiet",
        "docker-compose.java.local-vector.yml up -d --build postgres rabbitmq",
        "JAVA_STACK_SMOKE_STARTUP_TIMEOUT_SECONDS=120 JAVA_STACK_SMOKE_REQUIRE_VECTOR=true python3 scripts/smoke_java_stack.py",
    ):
        assert_contains("Makefile", makefile, needle)

    backend_smoke = read("backend/scripts/smoke_backend.py")
    for needle in (
        "DEFAULT_DATABASE_URL",
        "SMOKE_DATABASE_URL",
        "SMOKE_STARTUP_TIMEOUT_SECONDS",
        "--database-url",
        "--startup-timeout",
        "_configure_database_url_for_generated_account",
        "_wait_for_health",
    ):
        assert_contains("backend/scripts/smoke_backend.py", backend_smoke, needle)


def assert_smoke_cutover_coverage() -> None:
    stack_smoke = read("scripts/smoke_java_stack.py")
    for needle in (
        'public_path("uploadUrls")',
        "wait_for_gateway_ready(args)",
        'DEFAULT_GATEWAY_HEALTH_PATH = "/actuator/health"',
        "DEFAULT_IDENTITY_INTERNAL_BASE",
        "DEFAULT_SETTINGS_INTERNAL_BASE",
        "gateway auth probe",
        'internal_path("getAiWorkerHealth")',
        "probe_http_2xx",
        'public_path("me")',
        "JAVA_STACK_SMOKE_STARTUP_TIMEOUT_SECONDS",
        'public_path("listNotebooks")',
        'public_path("listSubjects")',
        "/notebooks must include the default notebook",
        "/subjects legacy alias must include the default notebook",
        '"total_chunks"',
        '"client_request_id": "smoke-qa"',
        '"smoke-spoofed-auth-header"',
        '"X-Authenticated-User-ID": "spoofed-user"',
        '"smoke-user-mismatch"',
        '"user_mismatch"',
        '"smoke-profile-mismatch"',
        "mismatched profile user reason",
        '"上一轮回答 1+1 时有没有联网搜索？"',
        '"给我出一道 1+1 的栈练习题"',
        "assert_bearer_refresh_and_logout(args.api_base, suffix)",
        'public_path("wechatMiniLogin")',
        'public_path("refresh")',
        'public_path("logout")',
        '"bearer refresh user"',
        '"bearer logout revoked refresh status"',
        "duplicate client_request_id should return the same durable job state",
        "force_expired_pending_chat",
        "expire_pending_chat_job_in_database",
        "conversation.chat_async_jobs",
        "expires_at = now() - interval '1 second'",
        '"chat_job_expired"',
        "JAVA_STACK_SKIP_EXPIRATION_SMOKE",
        "poll_job_until_failed",
        "def _bool_value",
        '_bool_value(last_response.get("retryable"))',
        '"smoke-unusable-external-"',
        '"usable_evidence_refs"',
        '"web-smoke-different"',
        "unusable external evidence failure reason",
        '"external_evidence_requires_judge"',
        '"notebook-isolation"',
        "assert_admin_gated_public_error",
        "system notebook update",
        "system notebook delete",
        "public notebook create",
        "public notebook update",
        "public notebook knowledge generation",
        'public_path("submitPracticeAttempt")',
        "wait_for_practice_attempt_projection",
        "duplicate practice attempt must reuse client_request_id idempotency",
        "dashboard refresh should project practice attempt",
        "learning_center_has_concept",
        '"smoke-worker-route-mismatch-"',
        '"smoke-wrong-practice-classification-"',
        "wrong practice classification failure reason",
        '"smoke-wrong-qa-classification-"',
        "wrong QA classification failure reason",
        "qa_result_wrong_public_classification",
        '"chat_response_contract_violation"',
        'publish_ai_command(ctx, "practiceGenerateRequest"',
        '"worker_request_channel_mismatch"',
        '"ai_task_route_mismatch"',
        '"smoke-practice-mismatch"',
        "mismatched latest quiz reason",
        'internal_path("triggerPendingMasteryEvaluations")',
        "pause_mastery_evaluate_request_routing",
        'publish_ai_result(ctx, "masteryEvaluateResult"',
        "wait_for_mastery_projection",
        "JAVA_STACK_MASTERY_EVALUATE_REQUEST_QUEUE",
        "assert_ai_worker_health",
        "ok or embedding-only degraded",
        'public_path("userMemory"',
        '"smoke-mastery-mismatch"',
        "mismatched memory reason",
        'public_path("knowledgeMastery"',
        'public_path("learningCenter"',
        'public_path("getModelSettings")',
        "MODEL_SWITCHING_STATUSES",
        "settings model config must expose generated model_switching_status enum",
        "settings model health must expose generated model_switching_status enum",
        "public settings model update",
        "assert_admin_gated_public_error",
        'public_path("langsmithHealth")',
        "LANGSMITH_HEALTH_STATUSES",
        "settings LangSmith health must expose generated status enum",
        '"has_api_key"',
    ):
        assert_contains("scripts/smoke_java_stack.py", stack_smoke, needle)
    for forbidden in ("if bool(", " = bool("):
        assert_not_contains("scripts/smoke_java_stack.py", stack_smoke, forbidden)

    for path in ("frontend/scripts/smoke-api-java.cjs", "frontend-weapp/scripts/smoke-api-java.cjs"):
        text = read(path)
        for needle in (
            "ingestNotebookUrls",
            "total_chunks",
            "upload",
            "createPracticePack",
            "submitPracticeAttempt",
            "fetchLearningCenter",
            "waitForDashboardPracticeProjection",
            "dashboard refresh should project practice attempt",
            "fetchModelConfig",
            "fetchModelHealth",
            "fetchLangSmithHealth",
            "has_api_key",
        ):
            assert_contains(path, text, needle)

    weapp_smoke = read("frontend-weapp/scripts/smoke-api-java.cjs")
    for needle in (
        "assertPersonalNotebookCrossUserIsolation",
        '"getNotebook"',
        '"updateNotebook"',
        '"uploadUrls"',
        "Taro cross-user updateNotebook",
        "expectedStatus: 404",
        "assertNotFoundEnvelope(crossUserUpdate",
    ):
        assert_contains("frontend-weapp/scripts/smoke-api-java.cjs", weapp_smoke, needle)

    frontend_compose_smoke = read("scripts/smoke_java_compose_frontend.py")
    for needle in (
        "build_public_service_api_path",
        "build_public_service_api_request",
        "JAVA_COMPOSE_FRONTEND_BASE_URL",
        "FRONTEND_SMOKE_STARTUP_TIMEOUT_SECONDS",
        'build_public_service_api_path("me")',
        "expected Java gateway auth 401",
        '"unauthorized"',
        "assert_bearer_auth_proxy",
        '"wechatMiniLogin"',
        '"wechatMiniRefresh"',
        "Authorization",
        "Bearer",
        "compose frontend bearer /auth/me",
        "compose frontend bearer refresh",
        "compose frontend bearer logout",
        "compose frontend bearer logout did not revoke refresh token",
        "assert_authenticated_frontend_proxy",
        '"legacyRegister"',
        '"sendRegisterCode"',
        '"completeRegister"',
        '"la_access_token"',
        "compose frontend cookie session",
        "assert_spoofed_authenticated_user_header_proxy",
        '"X-Authenticated-User-ID"',
        "compose frontend spoofed authenticated user header",
        "spoofed-user",
        "user_mismatch",
        "assert_auth_refresh_login_logout_proxy",
        '"refresh"',
        '"login"',
        '"logout"',
        '"changePassword"',
        "compose frontend sendRegisterCode",
        "compose frontend completeRegister",
        "compose frontend logout after completeRegister",
        "compose frontend refresh",
        "compose frontend logout did not clear /auth/me session",
        "compose frontend login cookie session",
        "compose frontend changePassword",
        "compose frontend changePassword did not revoke the old password credential",
        "compose frontend login after changePassword",
        "assert_profile_and_settings_proxy",
        "MODEL_SWITCHING_STATUSES",
        "LANGSMITH_HEALTH_STATUSES",
        '"getUserProfile"',
        '"updateUserProfile"',
        "compose frontend profile proxy",
        "compose-profile-mismatch",
        '"getModelSettings"',
        '"updateModelSettings"',
        '"modelHealth"',
        '"langsmithHealth"',
        "request_operation_error",
        "compose frontend updateModelSettings",
        "compose frontend settings LangSmith health must expose generated status enum",
        '"listNotebooks"',
        "compose frontend authenticated notebook proxy",
        "assert_subjects_legacy_alias_proxy",
        '"listSubjects"',
        '"getSubject"',
        '"subjectKnowledgeStatus"',
        "compose frontend legacy subject alias",
        "assert_admin_gated_public_notebook_mutations",
        "assert_admin_gated_public_error",
        '"createNotebook"',
        '"createSubject"',
        '"updateNotebook"',
        '"updateSubject"',
        '"deleteNotebook"',
        '"deleteSubject"',
        '"generateNotebookKnowledgeBase"',
        '"generateSubjectKnowledgeBase"',
        '"streamChat"',
        '"text/event-stream"',
        "assert_sse_events",
        '"answer_delta"',
        '"final_answer":"2"',
        "compose frontend /api/chat SSE",
        "request_chat_sse",
        '"1+2等于几"',
        "duplicate client_request_id did not reuse the original durable session",
        "request_chat_sync",
        '"chatSync"',
        "compose frontend /api/chat/sync",
        "simple fact must not expose a polling job",
        "assert_session_read_model",
        '"listSessions"',
        '"deleteSession"',
        "compose frontend listSessions",
        "unexpected replay/deleted session",
        "assert_forced_pending_polling_proxy",
        "pause_ai_request_routing",
        "resume_ai_request_routing",
        "publish_forced_failed_ai_result",
        "poll_chat_job_until_failed",
        "RABBITMQ_MANAGEMENT_BASE",
        "ai_task_exchange",
        "ai_task_routing_key",
        '"pollChatJob"',
        "compose frontend forced pending chat did not return pending",
        "compose frontend forced failed poll did not preserve retryable=false",
        "compose frontend duplicate failed pending chat did not reuse the original durable job_id",
        "assert_chat_routed_practice_generation_proxy",
        "poll_chat_job_until_completed",
        "wait_for_ai_worker_latest_quiz",
        "assert_ai_worker_quiz_item_metadata",
        '"practice_generation"',
        "QuestionGenerationGraph",
        "compose frontend chat-routed practice_generation did not return quiz_items",
        "compose frontend latestQuiz did not persist chat-generated AI worker pack",
        "assert_practice_dashboard_projection",
        '"practiceRecommendations"',
        "compose frontend practiceRecommendations",
        '"createPracticePack"',
        '"submitPracticeAttempt"',
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "compose frontend duplicate practice attempt did not reuse client_request_id idempotency",
        '"latestQuiz"',
        "wait_for_dashboard_practice_projection",
        '"userMemory"',
        '"knowledgeMastery"',
        '"learningCenter"',
        "compose frontend dashboard refresh did not project practice attempt",
    ):
        assert_contains("scripts/smoke_java_compose_frontend.py", frontend_compose_smoke, needle)


def assert_identity_data_contract() -> None:
    assert_sql_markers(
        "java-services/identity-service/src/main/resources/db/migration/V1__identity_auth.sql",
        "create table if not exists identity_users",
        "email varchar(320) not null unique",
        "wechat_openid varchar(160) unique",
        "agent_style_name varchar(120) not null default ''",
        "onboarding_completed boolean not null default false",
        "create table if not exists identity_refresh_tokens",
        "references identity_users(id) on delete cascade",
        "create table if not exists identity_register_codes",
        "idx_identity_register_codes_email_active",
    )
    assert_sql_markers(
        "java-services/identity-service/src/main/resources/db/migration/V2__identity_user_profile.sql",
        "add column if not exists agent_style_name",
        "add column if not exists agent_style_prompt",
        "add column if not exists onboarding_completed",
    )


def assert_conversation_data_contract() -> None:
    listener = read("java-services/conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListener.java")
    listener_test = read("java-services/conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListenerTest.java")
    for needle in (
        "resultRouteClassificationError",
        "qaResultClassificationError",
        "requiredQuestionTypeForJobRoute",
        "requiredPublicRouteForJobRoute",
        "AI result final_response.question_type must match the durable chat job route.",
        "AI result final_response.route must match the durable chat job route.",
        "QA AI result cannot claim a direct, practice, meta, or mastery boundary classification.",
    ):
        assert_contains(
            "java-services/conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListener.java",
            listener,
            needle,
        )
    for needle in (
        "practiceResultWithValidButWrongPublicClassificationFailsBeforeRecordingGeneratedPack",
        "qaResultCannotClaimPracticeGenerationClassification",
        "qaResultCannotClaimPracticeRoute",
        "masteryResultWithValidButWrongPublicRouteFailsBeforePublishingLearningEvents",
    ):
        assert_contains(
            "java-services/conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListenerTest.java",
            listener_test,
            needle,
        )
    assert_sql_markers(
        "java-services/conversation-service/src/main/resources/db/migration/V1__conversation_jobs.sql",
        "create table if not exists chat_async_jobs",
        "job_id varchar(100) primary key",
        "client_request_id varchar(160)",
        "request_payload jsonb not null default '{}'::jsonb",
        "result_json jsonb",
        "error_json jsonb",
        "expires_at timestamptz",
        "idx_chat_async_jobs_expires_at",
        "create unique index if not exists ix_chat_async_jobs_client_request_id",
        "where client_request_id is not null and client_request_id <> ''",
    )


def assert_knowledge_data_contract() -> None:
    knowledge_config = read("java-services/knowledge-service/src/main/resources/application.yml")
    knowledge_service = read("java-services/knowledge-service/src/main/java/com/learningassistant/knowledge/application/KnowledgeApplicationService.java")
    knowledge_service_test = read("java-services/knowledge-service/src/test/java/com/learningassistant/knowledge/application/KnowledgeApplicationServiceTest.java")
    assert_contains(
        "java-services/knowledge-service/src/main/resources/application.yml",
        knowledge_config,
        "local-text-fallback-enabled: ${KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED:false}",
    )
    assert_contains(
        "java-services/knowledge-service/src/main/java/com/learningassistant/knowledge/application/KnowledgeApplicationService.java",
        knowledge_service,
        "系统默认 notebook 不能修改",
    )
    assert_contains(
        "java-services/knowledge-service/src/test/java/com/learningassistant/knowledge/application/KnowledgeApplicationServiceTest.java",
        knowledge_service_test,
        "systemNotebookCannotBeUpdated",
    )
    assert_sql_markers(
        "java-services/knowledge-service/src/main/resources/db/migration/V1__knowledge_notebooks.sql",
        "create table if not exists knowledge_notebooks",
        "owner_user_id varchar(100) not null default ''",
        "system_default boolean not null default false",
        "create table if not exists kb_chunk",
        "notebook_id varchar(100) not null references knowledge_notebooks(id) on delete cascade",
        "metadata jsonb not null default '{}'::jsonb",
        "idx_kb_chunk_notebook_score",
        "insert into knowledge_notebooks",
        "'data-structure'",
        "'computer-network'",
    )
    assert_sql_markers(
        "java-services/knowledge-service/src/main/resources/db/migration/V2__knowledge_embedding_status.sql",
        "add column if not exists vector_id",
        "add column if not exists embedding_status",
        "add column if not exists embedding_model",
        "add column if not exists embedded_at",
        "idx_kb_chunk_embedding_status",
    )


def assert_practice_data_contract() -> None:
    assert_sql_markers(
        "java-services/practice-service/src/main/resources/db/migration/V1__practice.sql",
        "create table if not exists practice_packs",
        "client_request_id varchar(160)",
        "quiz_request jsonb not null default '{}'::jsonb",
        "items jsonb not null default '[]'::jsonb",
        "create unique index if not exists ix_practice_packs_client_request_id",
        "create table if not exists practice_attempts",
        "idempotency_key varchar(200) not null",
        "create unique index if not exists ix_practice_attempts_idempotency",
    )


def assert_mastery_data_contract() -> None:
    assert_sql_markers(
        "java-services/mastery-service/src/main/resources/db/migration/V1__mastery.sql",
        "create table if not exists mastery_learning_events",
        "hash_key varchar(200)",
        "payload jsonb not null default '{}'::jsonb",
        "create unique index if not exists ux_mastery_learning_events_user_hash",
        "create table if not exists mastery_user_memory",
        "create table if not exists mastery_snapshots",
        "create unique index if not exists ux_mastery_snapshots_user_subject_point",
    )
    assert_sql_markers(
        "java-services/mastery-service/src/main/resources/db/migration/V2__mastery_evaluation_triggers.sql",
        "add column if not exists mastery_evaluation_requested_at",
        "ix_mastery_learning_events_pending_evaluation",
        "where mastery_evaluation_requested_at is null",
    )


def assert_settings_data_contract() -> None:
    assert_sql_markers(
        "java-services/settings-service/src/main/resources/db/migration/V1__settings.sql",
        "create table if not exists settings_app_settings",
        "setting_key varchar(120) primary key",
        "setting_value text not null",
    )


def main() -> int:
    for service, schema in (
        ("identity-service", "identity"),
        ("knowledge-service", "knowledge"),
        ("conversation-service", "conversation"),
        ("practice-service", "practice"),
        ("mastery-service", "mastery"),
        ("settings-service", "settings"),
    ):
        assert_flyway_config(service, schema)

    assert_docker_compose_cutover()
    assert_identity_data_contract()
    assert_conversation_data_contract()
    assert_knowledge_data_contract()
    assert_practice_data_contract()
    assert_mastery_data_contract()
    assert_settings_data_contract()
    assert_smoke_cutover_coverage()
    print("java data cutover checks ok")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
