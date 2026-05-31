from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)


def _source(relative_path: str) -> str:
    return (BACKEND_ROOT / relative_path).read_text(encoding="utf-8")


class AdminIdentifierBoundaryContractTest(unittest.TestCase):
    def test_chat_job_repository_sanitizes_trace_identifiers_before_response(self) -> None:
        source = _source("app/infrastructure/db/repositories/admin_chat_jobs.py")

        for snippet in [
            "job_id=safe_admin_identifier(row.job_id)",
            "user_id=safe_admin_identifier(row.user_id)",
            "session_id=safe_admin_identifier(row.session_id)",
            "conversation_id=safe_admin_identifier(row.conversation_id)",
            "client_request_id=safe_admin_identifier(row.client_request_id)",
            "request_id=safe_admin_identifier(row.request_id)",
            "trace_id=safe_admin_identifier(row.trace_id)",
        ]:
            self.assertIn(snippet, source)

        for raw_assignment in [
            "job_id=row.job_id",
            "user_id=row.user_id",
            "session_id=row.session_id",
            "conversation_id=row.conversation_id",
            "client_request_id=row.client_request_id",
            "request_id=row.request_id",
            "trace_id=row.trace_id",
        ]:
            self.assertNotIn(raw_assignment, source)

    def test_graph_repository_sanitizes_trace_identifiers_before_response(self) -> None:
        source = _source("app/infrastructure/db/repositories/admin_graph_runs.py")

        for snippet in [
            "id=safe_admin_identifier(row.id)",
            "graph_version=safe_admin_identifier(row.graph_version)",
            "user_id=safe_admin_identifier(row.user_id)",
            "session_id=safe_admin_identifier(row.session_id)",
            "thread_id=safe_admin_identifier(row.thread_id)",
            "subject_id=safe_admin_identifier(row.subject_id)",
            "notebook_id=safe_admin_identifier(row.notebook_id)",
            "graph_run_id=safe_admin_identifier(row.graph_run_id)",
        ]:
            self.assertIn(snippet, source)

        for raw_assignment in [
            "id=row.id",
            "graph_version=row.graph_version",
            "user_id=row.user_id",
            "session_id=row.session_id",
            "thread_id=row.thread_id",
            "subject_id=row.subject_id",
            "notebook_id=row.notebook_id",
            "graph_run_id=row.graph_run_id",
        ]:
            self.assertNotIn(raw_assignment, source)

    def test_user_repository_sanitizes_user_identity_before_response(self) -> None:
        source = _source("app/infrastructure/db/repositories/admin_users.py")

        for snippet in [
            "id=safe_admin_identifier(user.id)",
            "email=safe_admin_text(user.email)",
            "display_name=safe_admin_text(",
            "agent_style_name=safe_admin_text(",
        ]:
            self.assertIn(snippet, source)

        for raw_assignment in [
            "id=user.id",
            "email=user.email",
            "display_name=(profile.display_name",
            "agent_style_name=(profile.agent_style_name",
        ]:
            self.assertNotIn(raw_assignment, source)

    def test_admin_service_sanitizes_write_response_and_audit_identifiers(self) -> None:
        source = _source("app/application/admin/service.py")

        for snippet in [
            "safe_user_id = safe_admin_identifier(record.id)",
            "safe_user_id = safe_admin_identifier(user_id)",
            "retry_job_id = safe_admin_identifier(job.get(\"job_id\") or job_id)",
            "safe_notebook_id = safe_admin_identifier(notebook.id)",
            "safe_subject_id = safe_admin_identifier(subject_id)",
            "safe_subject_id = safe_admin_identifier(result.subject_id)",
            "safe_question_id = safe_admin_identifier(retired_question_id)",
            "safe_run_id = safe_admin_identifier(result.run_id)",
            "target_id=safe_user_id",
            "target_id=retry_job_id",
            "target_id=safe_notebook_id",
            "target_id=safe_subject_id",
            "target_id=safe_question_id",
            "user_id=safe_user_id",
            "job_id=retry_job_id",
            "subject_id=safe_notebook_id",
            "subject_id=safe_subject_id",
            "question_id=safe_question_id",
            "run_id=safe_run_id",
        ]:
            self.assertIn(snippet, source)

        for raw_assignment in [
            "target_id=record.id",
            "target_id=user_id",
            "target_id=str(job.get(\"job_id\") or job_id)",
            "target_id=notebook.id",
            "target_id=subject_id",
            "target_id=retired_question_id",
            "target_id=result.user_id",
            "user_id=result.user_id",
            "job_id=str(job.get(\"job_id\") or job_id)",
            "subject_id=notebook.id",
            "subject_id=result.subject_id",
            "question_id=retired_question_id",
            "run_id=result.run_id",
        ]:
            self.assertNotIn(raw_assignment, source)

    def test_admin_service_sanitizes_principal_user_summary_before_response(self) -> None:
        source = _source("app/application/admin/service.py")

        for snippet in [
            "id=safe_admin_identifier(user.id)",
            "email=safe_admin_text(user.email)",
            "display_name=safe_admin_text(user.display_name)",
            "status=safe_admin_label(user.status)",
        ]:
            self.assertIn(snippet, source)

        for raw_assignment in [
            "id=user.id",
            "email=user.email",
            "display_name=user.display_name",
            "status=user.status",
        ]:
            self.assertNotIn(raw_assignment, source)


if __name__ == "__main__":
    unittest.main()
