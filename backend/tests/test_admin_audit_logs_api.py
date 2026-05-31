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

from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import (
    AdminAuditLogListResponse,
    AdminAuditLogRecord,
    AdminPrincipal,
    AdminUserSummary,
)


class AdminAuditLogsApiTest(unittest.TestCase):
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
        self.app = app
        self.client = TestClient(app)

    def test_list_audit_logs_requires_admin_read_permission(self) -> None:
        response = self.client.get("/api/admin/audit-logs")

        self.assertIn(response.status_code, {401, 403})

    def test_list_audit_logs_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_admin_read] = lambda: self.admin
        response_payload = AdminAuditLogListResponse(
            total=1,
            logs=[
                AdminAuditLogRecord(
                    id="audit-1",
                    actor_user_id="admin-user",
                    action="user.update_status",
                    target_type="user",
                    target_id="u1",
                    payload={"status": "disabled"},
                    created_at="2026-05-30T00:00:00+00:00",
                )
            ],
        )

        with patch("app.interfaces.api.admin.router.list_admin_audit_logs", return_value=response_payload) as mocked_list:
            response = self.client.get("/api/admin/audit-logs?actor_user_id=admin-user&limit=25")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["total"], 1)
        self.assertEqual(response.json()["logs"][0]["action"], "user.update_status")
        mocked_list.assert_called_once_with(actor_user_id="admin-user", limit=25)


if __name__ == "__main__":
    unittest.main()

