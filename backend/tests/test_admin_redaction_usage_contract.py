from __future__ import annotations

from pathlib import Path


BACKEND_ROOT = Path(__file__).resolve().parents[1]


def _read(relative_path: str) -> str:
    return (BACKEND_ROOT / relative_path).read_text(encoding="utf-8")


def test_admin_paths_reuse_shared_redaction_boundary() -> None:
    service = _read("app/application/admin/service.py")
    audit_logs = _read("app/infrastructure/db/repositories/admin_audit_logs.py")
    chat_jobs = _read("app/infrastructure/db/repositories/admin_chat_jobs.py")
    graph_runs = _read("app/infrastructure/db/repositories/admin_graph_runs.py")

    assert "from app.shared.admin_redaction import" in service
    assert "redact_admin_payload" in service
    assert "redact_admin_error_message" in service

    assert "from app.shared.admin_redaction import" in audit_logs
    assert "redact_admin_payload" in audit_logs

    assert "from app.shared.admin_redaction import" in chat_jobs
    assert "safe_admin_payload_keys" in chat_jobs
    assert "redact_admin_error_message" in chat_jobs

    assert "from app.shared.admin_redaction import" in graph_runs
    assert "safe_admin_payload_keys" in graph_runs

    for source in [service, audit_logs, chat_jobs, graph_runs]:
        assert "_SENSITIVE_KEY_PARTS =" not in source
        assert "SENSITIVE_ADMIN_ERROR_MARKERS" not in source
        assert "_contains_sensitive_marker" not in source


def test_shared_admin_redaction_is_not_imported_by_non_admin_app_paths() -> None:
    allowed = {
        "app/application/admin/service.py",
        "app/infrastructure/db/repositories/admin_audit_logs.py",
        "app/infrastructure/db/repositories/admin_chat_jobs.py",
        "app/infrastructure/db/repositories/admin_graph_runs.py",
    }

    actual = {
        path.relative_to(BACKEND_ROOT).as_posix()
        for path in (BACKEND_ROOT / "app").rglob("*.py")
        if "app.shared.admin_redaction" in path.read_text(encoding="utf-8")
    }

    assert actual == allowed
