from __future__ import annotations

import os
import sys
import unittest
from contextlib import contextmanager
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
from app.infrastructure.db.models import AdminRoleModel
from app.infrastructure.db.repositories.admin_roles import get_admin_role_record, upsert_admin_role_record
from app.shared.schemas.admin import AdminPermission


class AdminRolesRepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine("sqlite+pysqlite:///:memory:", future=True)
        self.SessionLocal = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        Base.metadata.create_all(bind=self.engine, tables=[AdminRoleModel.__table__])

    def tearDown(self) -> None:
        Base.metadata.drop_all(bind=self.engine, tables=[AdminRoleModel.__table__])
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

    def test_upsert_sanitizes_explicit_permissions_before_storage(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_roles.session_scope", self.session_scope):
            record = upsert_admin_role_record(
                user_id="admin-user",
                role="admin",
                permissions=[
                    f" {AdminPermission.ADMIN_READ.value} ",
                    "made_up:permission",
                    "*",
                    AdminPermission.USER_WRITE.value,
                    AdminPermission.USER_WRITE.value,
                ],
                granted_by="seed",
            )

        self.assertEqual(
            record.permissions,
            [AdminPermission.ADMIN_READ.value, AdminPermission.USER_WRITE.value],
        )
        with self.session_scope() as session:
            row = session.get(AdminRoleModel, "admin-user")
            self.assertEqual(
                row.permissions,
                [AdminPermission.ADMIN_READ.value, AdminPermission.USER_WRITE.value],
            )

    def test_get_sanitizes_legacy_unknown_permissions_on_read(self) -> None:
        with self.session_scope() as session:
            session.add(
                AdminRoleModel(
                    user_id="legacy-admin",
                    role="admin",
                    permissions=["*", "made_up:permission", AdminPermission.ADMIN_READ.value],
                    granted_by="legacy",
                )
            )

        with patch("app.infrastructure.db.repositories.admin_roles.session_scope", self.session_scope):
            record = get_admin_role_record("legacy-admin")

        self.assertEqual(record.permissions, [AdminPermission.ADMIN_READ.value])

    def test_get_ignores_legacy_non_list_permissions_on_read(self) -> None:
        with self.session_scope() as session:
            session.add(
                AdminRoleModel(
                    user_id="legacy-object-admin",
                    role="admin",
                    permissions={
                        AdminPermission.USER_WRITE.value: True,
                        AdminPermission.ADMIN_READ.value: True,
                    },
                    granted_by="legacy",
                )
            )

        with patch("app.infrastructure.db.repositories.admin_roles.session_scope", self.session_scope):
            record = get_admin_role_record("legacy-object-admin")

        self.assertEqual(record.permissions, [])

    def test_get_sanitizes_legacy_role_label_on_read(self) -> None:
        with self.session_scope() as session:
            session.add(
                AdminRoleModel(
                    user_id="legacy-role-admin",
                    role="support_admin api_key=secret-token",
                    permissions=[AdminPermission.ADMIN_READ.value],
                    granted_by="legacy",
                )
            )

        with patch("app.infrastructure.db.repositories.admin_roles.session_scope", self.session_scope):
            record = get_admin_role_record("legacy-role-admin")

        self.assertEqual(record.role, "other")
        self.assertNotIn("secret-token", str(record.model_dump()))
        self.assertNotIn("api_key", str(record.model_dump()))


if __name__ == "__main__":
    unittest.main()
