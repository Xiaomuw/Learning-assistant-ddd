from __future__ import annotations

import os
import sys
import unittest
from contextlib import contextmanager
from datetime import timedelta
from pathlib import Path
from unittest.mock import patch

from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.infrastructure.db.database import Base
from app.infrastructure.db.models import (
    AdminRoleModel,
    AuthRefreshTokenModel,
    ChatAsyncJobModel,
    ChatSessionModel,
    UserModel,
    UserProfileModel,
)
from app.infrastructure.db.repositories._shared import utcnow
from app.infrastructure.db.repositories.admin_users import (
    get_admin_user_detail_record,
    list_admin_user_records,
)


class AdminUsersRepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine("sqlite+pysqlite:///:memory:", future=True)
        self.SessionLocal = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        self.tables = [
            UserModel.__table__,
            UserProfileModel.__table__,
            AdminRoleModel.__table__,
            AuthRefreshTokenModel.__table__,
            ChatSessionModel.__table__,
            ChatAsyncJobModel.__table__,
        ]
        Base.metadata.create_all(bind=self.engine, tables=self.tables)

        now = utcnow()
        with self.session_scope() as session:
            session.add(UserModel(id="u-active", email="active@example.com", password_hash="secret-hash", status="active"))
            session.add(UserModel(id="u-disabled", email="disabled@example.com", password_hash="secret-hash", status="disabled"))
            session.add(UserModel(id="u-legacy", email="api_key-secret-token@example.com", password_hash="secret-hash", status="active api_key=secret-token"))
            session.add(UserProfileModel(user_id="u-active", display_name="Active Learner", agent_style_name="Socratic", onboarding_completed=True))
            session.add(UserProfileModel(user_id="u-legacy", display_name="secret-token Learner", agent_style_name="api_key=secret-token", onboarding_completed=True))
            session.add(AdminRoleModel(user_id="u-active", role="support_admin", permissions=["admin:read"], is_active=True, granted_by="seed"))
            session.add(AdminRoleModel(user_id="u-legacy", role="support_admin api_key=secret-token", permissions=["admin:read"], is_active=True, granted_by="seed"))
            session.add(
                AuthRefreshTokenModel(
                    id="token-active",
                    user_id="u-active",
                    token_jti="jti-active",
                    token_hash="refresh-secret-hash",
                    expires_at=now + timedelta(days=1),
                )
            )
            session.add(
                AuthRefreshTokenModel(
                    id="token-revoked",
                    user_id="u-active",
                    token_jti="jti-revoked",
                    token_hash="refresh-secret-hash",
                    expires_at=now + timedelta(days=1),
                    revoked_at=now,
                )
            )
            session.add(ChatSessionModel(id="session-1", user_id="u-active", subject_id="data-structure", title="敏感会话标题"))
            session.add(ChatAsyncJobModel(job_id="job-completed", user_id="u-active", session_id="session-1", request_id="r1", status="completed", request_payload={"message": "敏感问题"}))
            session.add(ChatAsyncJobModel(job_id="job-failed", user_id="u-active", session_id="session-1", request_id="r2", status="failed", error_message="敏感错误"))
            session.add(
                ChatAsyncJobModel(
                    job_id="job-legacy-sensitive-status",
                    user_id="u-active",
                    session_id="session-1",
                    request_id="r3",
                    status="failed api_key=secret-token",
                )
            )

    def tearDown(self) -> None:
        Base.metadata.drop_all(bind=self.engine, tables=self.tables)
        self.engine.dispose()

    @contextmanager
    def session_scope(self):
        session = self.SessionLocal()
        try:
            yield session
            session.commit()
        except Exception:
            session.rollback()
            raise
        finally:
            session.close()

    def test_list_users_returns_safe_admin_summaries(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_users.session_scope", self.session_scope):
            result = list_admin_user_records(limit=10, offset=0, status="active")

        payload = result.model_dump()
        self.assertEqual(payload["total"], 1)
        self.assertEqual(payload["users"][0]["id"], "u-active")
        self.assertEqual(payload["users"][0]["display_name"], "Active Learner")
        self.assertTrue(payload["users"][0]["is_admin"])
        self.assertEqual(payload["users"][0]["admin_role"], "support_admin")
        self.assertNotIn("secret-hash", str(payload))

    def test_list_users_sanitizes_legacy_status_and_role_labels(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_users.session_scope", self.session_scope):
            result = list_admin_user_records(limit=10, offset=0, q="legacy")

        payload = result.model_dump()
        self.assertEqual(payload["total"], 1)
        self.assertEqual(payload["users"][0]["email"], "[redacted]")
        self.assertEqual(payload["users"][0]["display_name"], "[redacted]")
        self.assertEqual(payload["users"][0]["status"], "other")
        self.assertEqual(payload["users"][0]["admin_role"], "other")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))

    def test_user_detail_sanitizes_sensitive_profile_display_text(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_users.session_scope", self.session_scope):
            detail = get_admin_user_detail_record("u-legacy")

        payload = detail.model_dump()
        self.assertEqual(payload["user"]["email"], "[redacted]")
        self.assertEqual(payload["user"]["display_name"], "[redacted]")
        self.assertEqual(payload["profile"]["display_name"], "[redacted]")
        self.assertEqual(payload["profile"]["agent_style_name"], "[redacted]")
        self.assertEqual(payload["user"]["status"], "other")
        self.assertEqual(payload["user"]["admin_role"], "other")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))

    def test_user_detail_returns_counts_without_sensitive_payloads(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_users.session_scope", self.session_scope):
            detail = get_admin_user_detail_record("u-active")

        payload = detail.model_dump()
        self.assertEqual(payload["active_refresh_token_count"], 1)
        self.assertEqual(payload["chat_session_count"], 1)
        self.assertEqual(payload["chat_async_jobs"], {"total": 3, "by_status": {"completed": 1, "failed": 1, "other": 1}})
        self.assertEqual(payload["profile"]["agent_style_name"], "Socratic")
        self.assertNotIn("refresh-secret-hash", str(payload))
        self.assertNotIn("敏感", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(payload))


if __name__ == "__main__":
    unittest.main()
