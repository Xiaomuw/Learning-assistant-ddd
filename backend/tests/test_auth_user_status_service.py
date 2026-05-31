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
os.environ.setdefault("JWT_SECRET_KEY", "test-secret-key-with-32-byte-length")

from app.application.auth.service import revoke_user_refresh_tokens, set_user_account_status
from app.application.errors import NotFoundError, ValidationError
from app.shared.schemas.contracts import AuthUserCredentialsRecord


class AuthUserStatusServiceTest(unittest.TestCase):
    def test_disable_user_updates_status_and_revokes_refresh_tokens(self) -> None:
        record = AuthUserCredentialsRecord(
            id="user-1",
            email="learner@example.com",
            password_hash="secret-hash",
            status="disabled",
        )

        with (
            patch("app.application.auth.service.update_user_status_record", return_value=record) as mocked_update,
            patch("app.application.auth.service.revoke_refresh_tokens_for_user") as mocked_revoke,
        ):
            result = set_user_account_status(user_id="user-1", status="disabled")

        self.assertEqual(result.status, "disabled")
        mocked_update.assert_called_once_with("user-1", "disabled")
        mocked_revoke.assert_called_once_with("user-1")

    def test_enable_user_does_not_revoke_refresh_tokens(self) -> None:
        record = AuthUserCredentialsRecord(
            id="user-1",
            email="learner@example.com",
            password_hash="secret-hash",
            status="active",
        )

        with (
            patch("app.application.auth.service.update_user_status_record", return_value=record),
            patch("app.application.auth.service.revoke_refresh_tokens_for_user") as mocked_revoke,
        ):
            result = set_user_account_status(user_id="user-1", status="active")

        self.assertEqual(result.status, "active")
        mocked_revoke.assert_not_called()

    def test_rejects_invalid_status(self) -> None:
        with self.assertRaises(ValidationError):
            set_user_account_status(user_id="user-1", status="pending")

    def test_missing_user_maps_to_not_found(self) -> None:
        with patch("app.application.auth.service.update_user_status_record", return_value=None):
            with self.assertRaises(NotFoundError):
                set_user_account_status(user_id="missing", status="disabled")

    def test_revoke_user_refresh_tokens_requires_existing_user(self) -> None:
        record = AuthUserCredentialsRecord(
            id="user-1",
            email="learner@example.com",
            password_hash="secret-hash",
            status="active",
        )

        with (
            patch("app.application.auth.service.get_user_auth_record_by_id", return_value=record) as mocked_get,
            patch("app.application.auth.service.revoke_refresh_tokens_for_user", return_value=2) as mocked_revoke,
        ):
            revoked_count = revoke_user_refresh_tokens(user_id="user-1")

        self.assertEqual(revoked_count, 2)
        mocked_get.assert_called_once_with("user-1")
        mocked_revoke.assert_called_once_with("user-1")

    def test_revoke_user_refresh_tokens_maps_missing_user_to_not_found(self) -> None:
        with patch("app.application.auth.service.get_user_auth_record_by_id", return_value=None):
            with self.assertRaises(NotFoundError):
                revoke_user_refresh_tokens(user_id="missing")


if __name__ == "__main__":
    unittest.main()
