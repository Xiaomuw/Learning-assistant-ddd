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

from app.application.errors import NotFoundError
from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import (
    AdminChatAsyncJobDetailResponse,
    AdminChatAsyncJobListItem,
    AdminChatAsyncJobListResponse,
    AdminPrincipal,
    AdminUserSummary,
)


class AdminChatJobsApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="support_admin",
            permissions=["admin:read"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        app.dependency_overrides[admin_router.require_admin_read] = lambda: self.admin
        self.client = TestClient(app)

    def test_list_chat_async_jobs_contract(self) -> None:
        response_payload = AdminChatAsyncJobListResponse(
            total=1,
            limit=20,
            offset=0,
            jobs=[
                AdminChatAsyncJobListItem(
                    job_id="job-1",
                    user_id="u1",
                    session_id="s1",
                    request_id="r1",
                    status="pending",
                )
            ],
        )

        with patch("app.interfaces.api.admin.router.list_admin_chat_async_jobs", return_value=response_payload) as mocked_list:
            response = self.client.get("/api/admin/chat-async-jobs?limit=20&status=pending&user_id=u1&session_id=s1")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["jobs"][0]["job_id"], "job-1")
        mocked_list.assert_called_once_with(
            limit=20,
            offset=0,
            status="pending",
            user_id="u1",
            session_id="s1",
        )

    def test_get_chat_async_job_detail_maps_not_found(self) -> None:
        with patch(
            "app.interfaces.api.admin.router.get_admin_chat_async_job_detail",
            side_effect=NotFoundError("chat_async_job 'missing' 不存在"),
        ):
            response = self.client.get("/api/admin/chat-async-jobs/missing")

        self.assertEqual(response.status_code, 404)
        self.assertIn("missing", response.json()["detail"])

    def test_get_chat_async_job_detail_contract_omits_raw_payload(self) -> None:
        detail = AdminChatAsyncJobDetailResponse(
            job=AdminChatAsyncJobListItem(
                job_id="job-1",
                user_id="u1",
                session_id="s1",
                request_id="r1",
                status="failed",
                error_code="provider_error",
                error_message="[redacted]",
                has_request_payload=True,
                has_error=True,
            ),
            request_payload_keys=["message", "[redacted_key]"],
            error_keys=["reason", "[redacted_key]"],
        )

        with patch("app.interfaces.api.admin.router.get_admin_chat_async_job_detail", return_value=detail):
            response = self.client.get("/api/admin/chat-async-jobs/job-1")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["job"]["error_message"], "[redacted]")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("敏感问题正文", str(payload))
        self.assertNotIn("敏感答案正文", str(payload))


if __name__ == "__main__":
    unittest.main()
