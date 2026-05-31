from __future__ import annotations

from pathlib import Path


BACKEND_ROOT = Path(__file__).resolve().parents[1]


def _read(relative_path: str) -> str:
    return (BACKEND_ROOT / relative_path).read_text(encoding="utf-8")


def test_admin_audit_repository_redacts_payloads_on_read_and_write() -> None:
    source = _read("app/infrastructure/db/repositories/admin_audit_logs.py")

    assert "payload=_safe_admin_audit_payload(row.payload_json)" in source
    assert "payload_json=_safe_admin_audit_payload(payload)" in source
    assert "redact_admin_payload(dict(value))" in source
    assert "payload=dict(row.payload_json or {})" not in source
    assert "payload_json=dict(payload or {})" not in source
    assert "dict(row.payload_json or {})" not in source
    assert "dict(payload or {})" not in source


def test_admin_chat_job_repository_never_returns_raw_job_payloads() -> None:
    source = _read("app/infrastructure/db/repositories/admin_chat_jobs.py")

    assert "request_payload_keys=safe_admin_payload_keys(row.request_payload)" in source
    assert "result_keys=safe_admin_payload_keys(row.result_json)" in source
    assert "error_keys=safe_admin_payload_keys(row.error_json)" in source
    assert "error_message=redact_admin_error_message(row.error_message)" in source
    assert "final_answer_chars=len(str(row.final_answer or \"\"))" in source

    for forbidden in [
        "request_payload=row.request_payload",
        "result_json=row.result_json",
        "error_json=row.error_json",
        "final_answer=row.final_answer",
        "error_message=row.error_message",
    ]:
        assert forbidden not in source


def test_admin_graph_repository_never_returns_raw_graph_payloads() -> None:
    source = _read("app/infrastructure/db/repositories/admin_graph_runs.py")

    assert "metadata_keys=safe_admin_payload_keys(row.metadata_json)" in source
    assert "inputs_summary_keys=safe_admin_payload_keys(row.inputs_summary)" in source
    assert "outputs_summary_keys=safe_admin_payload_keys(row.outputs_summary)" in source

    for forbidden in [
        "metadata_json=row.metadata_json",
        "inputs_summary=row.inputs_summary",
        "outputs_summary=row.outputs_summary",
        "input_summary=row.input_summary",
        "output_summary=row.output_summary",
    ]:
        assert forbidden not in source


def test_admin_user_repository_returns_only_safe_summaries() -> None:
    source = _read("app/infrastructure/db/repositories/admin_users.py")

    assert "active_refresh_token_count=_count_active_refresh_tokens(session, normalized_user_id)" in source
    assert "chat_session_count=_count_chat_sessions(session, normalized_user_id)" in source
    assert "chat_async_jobs=_chat_job_summary(session, normalized_user_id)" in source
    assert "select(ChatAsyncJobModel.status, func.count())" in source
    assert ".group_by(ChatAsyncJobModel.status)" in source

    for forbidden in [
        "password_hash=user.password_hash",
        "password_hash=row.password_hash",
        "token_hash=",
        "refresh_token=",
        "session_content=",
        "messages=",
        "request_payload=",
        "result_json=",
        "error_json=",
        "final_answer=",
    ]:
        assert forbidden not in source
