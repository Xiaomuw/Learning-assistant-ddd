from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.infrastructure.db.models import AdminRoleModel


class AdminRoleModelContractTest(unittest.TestCase):
    def test_admin_role_model_keeps_required_permission_columns(self) -> None:
        table = AdminRoleModel.__table__
        columns = table.c

        for column_name in [
            "user_id",
            "role",
            "permissions",
            "is_active",
            "granted_by",
            "created_at",
            "updated_at",
        ]:
            with self.subTest(column=column_name):
                self.assertIn(column_name, columns)

        self.assertFalse(columns.user_id.nullable)
        self.assertFalse(columns.role.nullable)
        self.assertFalse(columns.permissions.nullable)
        self.assertFalse(columns.is_active.nullable)
        self.assertFalse(columns.created_at.nullable)
        self.assertFalse(columns.updated_at.nullable)

    def test_admin_role_model_keeps_one_role_record_per_user_constraint(self) -> None:
        table = AdminRoleModel.__table__
        primary_key_columns = tuple(column.name for column in table.primary_key.columns)

        self.assertEqual(primary_key_columns, ("user_id",))

    def test_admin_role_model_keeps_lookup_indexes(self) -> None:
        index_names = {index.name for index in AdminRoleModel.__table__.indexes}

        self.assertIn("idx_admin_roles_active_role", index_names)


if __name__ == "__main__":
    unittest.main()
