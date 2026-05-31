from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.admin.service import retry_admin_chat_async_job, run_admin_chat_async_job_retry
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary


class AdminChatJobRetryServiceTest(unittest.TestCase):
    def test_retry_admin_chat_job_schedules_and_audits(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "chat_job:write"],
        )
        pending_job = {
            "job_id": "job-1",
            "status": "pending",
            "request_id": "retry-r1",
        }

        with (
            patch("app.application.admin.service.schedule_chat_async_job_retry", return_value=pending_job) as mocked_schedule,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = retry_admin_chat_async_job(actor=actor, job_id="job-1")

        self.assertEqual(result.job_id, "job-1")
        self.assertEqual(result.status, "pending")
        self.assertEqual(result.retry_request_id, "retry-r1")
        mocked_schedule.assert_called_once_with(job_id="job-1")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="chat_async_job.retry",
            target_type="chat_async_job",
            target_id="job-1",
            payload={
                "status": "pending",
                "retry_request_id": "retry-r1",
            },
        )

    def test_retry_admin_chat_job_sanitizes_status_in_response_and_audit(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "chat_job:write"],
        )
        pending_job = {
            "job_id": "job-1",
            "status": "pending api_key=secret-token",
            "request_id": "retry-r1",
        }

        with (
            patch("app.application.admin.service.schedule_chat_async_job_retry", return_value=pending_job),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = retry_admin_chat_async_job(actor=actor, job_id="job-1")

        self.assertEqual(result.status, "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        mocked_audit.assert_called_once()
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["status"], "other")
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))

    def test_retry_admin_chat_job_sanitizes_job_id_in_response_and_audit_target(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "chat_job:write"],
        )
        pending_job = {
            "job_id": "job-1 api_key=secret-token",
            "status": "pending",
            "request_id": "retry-r1",
        }

        with (
            patch("app.application.admin.service.schedule_chat_async_job_retry", return_value=pending_job) as mocked_schedule,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = retry_admin_chat_async_job(actor=actor, job_id="job-1 api_key=secret-token")

        mocked_schedule.assert_called_once_with(job_id="job-1 api_key=secret-token")
        self.assertEqual(result.job_id, "other")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        self.assertNotIn("api_key", str(result.model_dump()))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))

    def test_retry_admin_chat_job_sanitizes_retry_request_id_in_response_and_audit(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "chat_job:write"],
        )
        pending_job = {
            "job_id": "job-1",
            "status": "pending",
            "request_id": "/tmp/retry-secret-token.json",
        }

        with (
            patch("app.application.admin.service.schedule_chat_async_job_retry", return_value=pending_job),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = retry_admin_chat_async_job(actor=actor, job_id="job-1")

        self.assertEqual(result.retry_request_id, "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["retry_request_id"], "other")
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("/tmp", str(audit_payload))

    def test_run_admin_chat_async_job_retry_delegates_to_chat_runtime(self) -> None:
        with patch("app.application.admin.service.run_chat_async_job_retry") as mocked_run:
            run_admin_chat_async_job_retry("job-1")

        mocked_run.assert_called_once_with("job-1")


if __name__ == "__main__":
    unittest.main()
