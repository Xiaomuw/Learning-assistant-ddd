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

from app.application.admin.service import update_admin_user_status
from app.application.admin.service import revoke_admin_user_refresh_tokens
from app.shared.schemas.admin import (
    AdminPrincipal,
    AdminResourceSummary,
    AdminUserDetailResponse,
    AdminUserListItem,
    AdminUserProfileSummary,
    AdminUserSummary,
)
from app.shared.schemas.contracts import AuthUserCredentialsRecord


class AdminUserWritesServiceTest(unittest.TestCase):
    def _actor(self) -> AdminPrincipal:
        return AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="super_admin",
            permissions=["admin:read", "user:write"],
        )

    def test_update_admin_user_status_uses_auth_service_and_audits(self) -> None:
        actor = self._actor()
        auth_record = AuthUserCredentialsRecord(
            id="user-1",
            email="learner@example.com",
            password_hash="secret-hash",
            status="disabled",
        )
        detail = AdminUserDetailResponse(
            user=AdminUserListItem(id="user-1", email="learner@example.com", status="disabled"),
            profile=AdminUserProfileSummary(),
            chat_async_jobs=AdminResourceSummary(),
        )

        with (
            patch("app.application.admin.service.set_user_account_status", return_value=auth_record) as mocked_set,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
            patch("app.application.admin.service.get_admin_user_detail", return_value=detail) as mocked_detail,
        ):
            result = update_admin_user_status(actor=actor, user_id="user-1", status="disabled")

        self.assertEqual(result.user.status, "disabled")
        mocked_set.assert_called_once_with(user_id="user-1", status="disabled")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="user.update_status",
            target_type="user",
            target_id="user-1",
            payload={"status": "disabled"},
        )
        mocked_detail.assert_called_once_with("user-1")

    def test_update_admin_user_status_sanitizes_response_and_audit_target(self) -> None:
        actor = self._actor()
        auth_record = AuthUserCredentialsRecord(
            id="user-1 api_key=secret-token",
            email="learner@example.com",
            password_hash="secret-hash",
            status="disabled api_key=secret-token",
        )
        detail = AdminUserDetailResponse(
            user=AdminUserListItem(
                id="user-1 api_key=secret-token",
                email="learner@example.com",
                status="disabled api_key=secret-token",
                admin_role="support_admin api_key=secret-token",
            ),
            profile=AdminUserProfileSummary(),
            chat_async_jobs=AdminResourceSummary(),
        )

        with (
            patch("app.application.admin.service.set_user_account_status", return_value=auth_record) as mocked_set,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
            patch("app.application.admin.service.get_admin_user_detail", return_value=detail) as mocked_detail,
        ):
            result = update_admin_user_status(
                actor=actor,
                user_id="user-1 api_key=secret-token",
                status="disabled api_key=secret-token",
            )

        mocked_set.assert_called_once_with(user_id="user-1 api_key=secret-token", status="disabled api_key=secret-token")
        mocked_detail.assert_called_once_with("user-1 api_key=secret-token")
        self.assertEqual(result.user.id, "other")
        self.assertEqual(result.user.status, "other")
        self.assertEqual(result.user.admin_role, "other")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        self.assertEqual(mocked_audit.call_args.kwargs["payload"]["status"], "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        self.assertNotIn("api_key", str(result.model_dump()))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))

    def test_revoke_admin_user_refresh_tokens_uses_auth_service_and_audits(self) -> None:
        actor = self._actor()

        with (
            patch("app.application.admin.service.revoke_user_refresh_tokens", return_value=3) as mocked_revoke,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = revoke_admin_user_refresh_tokens(actor=actor, user_id="user-1")

        self.assertEqual(result.user_id, "user-1")
        self.assertEqual(result.revoked_token_count, 3)
        mocked_revoke.assert_called_once_with(user_id="user-1")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="user.revoke_refresh_tokens",
            target_type="user",
            target_id="user-1",
            payload={"revoked_token_count": 3},
        )

    def test_revoke_admin_user_refresh_tokens_sanitizes_response_and_audit_target(self) -> None:
        actor = self._actor()

        with (
            patch("app.application.admin.service.revoke_user_refresh_tokens", return_value=3) as mocked_revoke,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = revoke_admin_user_refresh_tokens(actor=actor, user_id="user-1 api_key=secret-token")

        mocked_revoke.assert_called_once_with(user_id="user-1 api_key=secret-token")
        self.assertEqual(result.user_id, "other")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        self.assertNotIn("api_key", str(result.model_dump()))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))


if __name__ == "__main__":
    unittest.main()
