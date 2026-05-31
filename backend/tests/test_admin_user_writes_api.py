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
    AdminPrincipal,
    AdminResourceSummary,
    AdminUserDetailResponse,
    AdminUserListItem,
    AdminUserProfileSummary,
    AdminUserSummary,
)


class AdminUserWritesApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="super_admin",
            permissions=["admin:read", "user:write"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.app = app
        self.client = TestClient(app)

    def _detail(self, *, status: str) -> AdminUserDetailResponse:
        return AdminUserDetailResponse(
            user=AdminUserListItem(
                id="user-1",
                email="learner@example.com",
                display_name="学习者",
                status=status,
            ),
            profile=AdminUserProfileSummary(display_name="学习者"),
            active_refresh_token_count=0,
            chat_session_count=0,
            chat_async_jobs=AdminResourceSummary(),
        )

    def test_update_user_status_requires_user_write_permission(self) -> None:
        response = self.client.post(
            "/api/admin/users/user-1/status",
            json={"status": "disabled"},
        )

        self.assertIn(response.status_code, {401, 403})

    def test_update_user_status_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_user_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.update_admin_user_status",
            return_value=self._detail(status="disabled"),
        ) as mocked_update:
            response = self.client.post(
                "/api/admin/users/user-1/status",
                json={"status": "disabled"},
            )

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["user"]["status"], "disabled")
        mocked_update.assert_called_once_with(actor=self.admin, user_id="user-1", status="disabled")
        self.assertNotIn("password_hash", str(response.json()))
        self.assertNotIn("token_hash", str(response.json()))

    def test_update_user_status_rejects_unknown_status_before_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_user_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.update_admin_user_status",
        ) as mocked_update:
            response = self.client.post(
                "/api/admin/users/user-1/status",
                json={"status": "pending"},
            )

        self.assertEqual(response.status_code, 422)
        mocked_update.assert_not_called()

    def test_update_user_status_rejects_extra_body_fields_before_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_user_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.update_admin_user_status",
        ) as mocked_update:
            response = self.client.post(
                "/api/admin/users/user-1/status",
                json={"status": "disabled", "reason": "raw operator note must not enter admin service"},
            )

        self.assertEqual(response.status_code, 422)
        mocked_update.assert_not_called()

    def test_revoke_user_refresh_tokens_requires_user_write_permission(self) -> None:
        response = self.client.post("/api/admin/users/user-1/refresh-tokens/revoke")

        self.assertIn(response.status_code, {401, 403})

    def test_revoke_user_refresh_tokens_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_user_write_admin] = lambda: self.admin
        with patch("app.interfaces.api.admin.router.revoke_admin_user_refresh_tokens") as mocked_revoke:
            mocked_revoke.return_value = {
                "user_id": "user-1",
                "revoked_token_count": 2,
                "message": "已撤销 2 个 refresh token",
            }
            response = self.client.post("/api/admin/users/user-1/refresh-tokens/revoke")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["revoked_token_count"], 2)
        mocked_revoke.assert_called_once_with(actor=self.admin, user_id="user-1")
        self.assertNotIn("token_hash", str(response.json()))


if __name__ == "__main__":
    unittest.main()
