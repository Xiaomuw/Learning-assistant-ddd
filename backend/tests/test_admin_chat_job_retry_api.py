from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.errors import ValidationError
from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import (
    AdminChatAsyncJobRetryResponse,
    AdminPrincipal,
    AdminUserSummary,
)


class AdminChatJobRetryApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="ops_admin",
            permissions=["admin:read", "chat_job:write"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.app = app
        self.client = TestClient(app)

    def test_retry_chat_job_requires_chat_job_write_permission(self) -> None:
        response = self.client.post("/api/admin/chat-async-jobs/job-1/retry")

        self.assertIn(response.status_code, {401, 403})

    def test_retry_chat_job_schedules_background_retry(self) -> None:
        self.app.dependency_overrides[admin_router.require_chat_job_write_admin] = lambda: self.admin
        retry_response = AdminChatAsyncJobRetryResponse(
            job_id="job-1",
            status="pending",
            retry_request_id="retry-r1",
            message="chat job 已重新排队执行",
        )

        with (
            patch("app.interfaces.api.admin.router.retry_admin_chat_async_job", return_value=retry_response) as mocked_retry,
            patch("app.interfaces.api.admin.router.run_admin_chat_async_job_retry") as mocked_run,
        ):
            response = self.client.post("/api/admin/chat-async-jobs/job-1/retry")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["status"], "pending")
        mocked_retry.assert_called_once_with(actor=self.admin, job_id="job-1")
        mocked_run.assert_called_once_with(job_id="job-1")

    def test_retry_chat_job_maps_validation_error(self) -> None:
        self.app.dependency_overrides[admin_router.require_chat_job_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.retry_admin_chat_async_job",
            side_effect=ValidationError("仅支持重试 failed 状态的 chat job"),
        ):
            response = self.client.post("/api/admin/chat-async-jobs/job-1/retry")

        self.assertEqual(response.status_code, 400)
        self.assertIn("failed", response.json()["detail"])


if __name__ == "__main__":
    unittest.main()
