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
    AdminPrincipal,
    AdminResourceSummary,
    AdminUserDetailResponse,
    AdminUserListItem,
    AdminUserListResponse,
    AdminUserProfileSummary,
    AdminUserSummary,
)


class AdminUsersApiTest(unittest.TestCase):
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

    def test_list_users_returns_safe_contract(self) -> None:
        response_payload = AdminUserListResponse(
            total=1,
            limit=20,
            offset=0,
            users=[
                AdminUserListItem(
                    id="u1",
                    email="learner@example.com",
                    display_name="学习者",
                    status="active",
                    is_admin=False,
                )
            ],
        )

        with patch("app.interfaces.api.admin.router.list_admin_users", return_value=response_payload) as mocked_list:
            response = self.client.get("/api/admin/users?limit=20&offset=0&q=learner")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["users"][0]["email"], "learner@example.com")
        mocked_list.assert_called_once_with(limit=20, offset=0, status=None, q="learner")

    def test_get_user_detail_maps_not_found(self) -> None:
        with patch(
            "app.interfaces.api.admin.router.get_admin_user_detail",
            side_effect=NotFoundError("用户 'missing' 不存在"),
        ):
            response = self.client.get("/api/admin/users/missing")

        self.assertEqual(response.status_code, 404)
        self.assertIn("missing", response.json()["detail"])

    def test_get_user_detail_returns_counts_without_sensitive_fields(self) -> None:
        detail = AdminUserDetailResponse(
            user=AdminUserListItem(
                id="u1",
                email="learner@example.com",
                display_name="学习者",
                status="active",
            ),
            profile=AdminUserProfileSummary(
                display_name="学习者",
                agent_style_name="Socratic",
                onboarding_completed=True,
            ),
            active_refresh_token_count=2,
            chat_session_count=3,
            chat_async_jobs=AdminResourceSummary(total=1, by_status={"pending": 1}),
        )

        with patch("app.interfaces.api.admin.router.get_admin_user_detail", return_value=detail):
            response = self.client.get("/api/admin/users/u1")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["active_refresh_token_count"], 2)
        self.assertEqual(payload["chat_session_count"], 3)
        self.assertNotIn("password_hash", str(payload))
        self.assertNotIn("token_hash", str(payload))


if __name__ == "__main__":
    unittest.main()
