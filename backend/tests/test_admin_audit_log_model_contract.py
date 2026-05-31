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

from app.infrastructure.db.models import AdminAuditLogModel


class AdminAuditLogModelContractTest(unittest.TestCase):
    def test_admin_audit_log_model_keeps_required_traceability_columns(self) -> None:
        table = AdminAuditLogModel.__table__
        columns = table.c

        for column_name in [
            "id",
            "actor_user_id",
            "action",
            "target_type",
            "target_id",
            "payload_json",
            "created_at",
        ]:
            with self.subTest(column=column_name):
                self.assertIn(column_name, columns)

        self.assertFalse(columns.actor_user_id.nullable)
        self.assertFalse(columns.action.nullable)
        self.assertFalse(columns.target_type.nullable)
        self.assertFalse(columns.target_id.nullable)
        self.assertFalse(columns.payload_json.nullable)
        self.assertFalse(columns.created_at.nullable)
        self.assertIsNone(columns.target_id.default)
        self.assertIsNone(columns.target_id.server_default)

    def test_admin_audit_log_model_keeps_lookup_indexes(self) -> None:
        index_names = {index.name for index in AdminAuditLogModel.__table__.indexes}

        self.assertIn("idx_admin_audit_logs_actor_created", index_names)
        self.assertIn("idx_admin_audit_logs_target", index_names)
        self.assertIn("idx_admin_audit_logs_action", index_names)

    def test_admin_audit_log_migration_does_not_default_target_id_to_empty_string(self) -> None:
        migration = (BACKEND_ROOT / "alembic" / "versions" / "0015_admin_security.py").read_text(encoding="utf-8")

        self.assertIn('sa.Column("target_id", sa.String(160), nullable=False)', migration)
        self.assertNotIn('sa.Column("target_id", sa.String(160), nullable=False, server_default="")', migration)


if __name__ == "__main__":
    unittest.main()
