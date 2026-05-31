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
from app.infrastructure.db.models import AdminAuditLogModel
from app.infrastructure.db.repositories.admin_audit_logs import (
    list_admin_audit_log_records,
    record_admin_audit_log,
)


class AdminAuditLogsRepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine("sqlite+pysqlite:///:memory:", future=True)
        self.SessionLocal = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        self.tables = [AdminAuditLogModel.__table__]
        Base.metadata.create_all(bind=self.engine, tables=self.tables)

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

    def test_record_admin_audit_log_redacts_payload_defensively(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            record = record_admin_audit_log(
                actor_user_id="admin-user",
                action="contract.defensive_redaction",
                target_type="contract",
                target_id="audit-log",
                payload={
                    "safe_count": 1,
                    "operator_note": "api_key=operator-note-secret",
                    "message": "raw learner message",
                    "nested": {
                        "api_key": "secret-key",
                        "final_answer": "raw model answer",
                    },
                },
            )
            logs = list_admin_audit_log_records(actor_user_id="admin-user", limit=10)

        encoded = str(record.payload)
        self.assertEqual(record.actor_user_id, "admin-user")
        self.assertEqual(logs[0].payload, record.payload)
        self.assertEqual(record.payload["operator_note"], "[redacted]")
        self.assertIn("safe_count", encoded)
        self.assertIn("[redacted_key]", encoded)
        self.assertNotIn("message", encoded)
        self.assertNotIn("api_key", encoded)
        self.assertNotIn("final_answer", encoded)
        self.assertNotIn("raw learner message", encoded)
        self.assertNotIn("operator-note-secret", encoded)
        self.assertNotIn("secret-key", encoded)
        self.assertNotIn("raw model answer", encoded)

    def test_record_admin_audit_log_tolerates_non_object_payload_defensively(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            record = record_admin_audit_log(
                actor_user_id="admin-user",
                action="contract.malformed_payload",
                target_type="contract",
                target_id="audit-log",
                payload=["message", {"api_key": "secret-key"}],  # type: ignore[arg-type]
            )
            logs = list_admin_audit_log_records(actor_user_id="admin-user", limit=10)

        self.assertEqual(record.payload, {})
        self.assertEqual(logs[0].payload, {})

    def test_record_admin_audit_log_sanitizes_traceability_metadata(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            record = record_admin_audit_log(
                actor_user_id="admin-user",
                action="contract.api_key=secret-token",
                target_type="contract secret-token",
                target_id="/tmp/secret-token.json",
                payload={},
            )
            logs = list_admin_audit_log_records(actor_user_id="admin-user", limit=10)

        self.assertEqual(record.actor_user_id, "admin-user")
        self.assertEqual(record.action, "other")
        self.assertEqual(record.target_type, "other")
        self.assertEqual(record.target_id, "other")
        self.assertEqual(logs[0].action, "other")
        self.assertNotIn("secret-token", str(record.model_dump()))
        self.assertNotIn("api_key", str(record.model_dump()))

    def test_record_admin_audit_log_requires_traceability_fields(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            with self.assertRaises(ValueError):
                record_admin_audit_log(
                    actor_user_id="",
                    action="contract.invalid",
                    target_type="contract",
                    target_id="contract",
                )
            with self.assertRaises(ValueError):
                record_admin_audit_log(
                    actor_user_id="admin-user",
                    action="",
                    target_type="contract",
                    target_id="contract",
                )
            with self.assertRaises(ValueError):
                record_admin_audit_log(
                    actor_user_id="admin-user",
                    action="contract.invalid",
                    target_type="",
                    target_id="contract",
                )
            with self.assertRaises(ValueError):
                record_admin_audit_log(
                    actor_user_id="admin-user",
                    action="contract.invalid",
                    target_type="contract",
                    target_id="",
                )

    def test_list_admin_audit_log_records_redacts_legacy_raw_payloads(self) -> None:
        with self.session_scope() as session:
            session.add(
                AdminAuditLogModel(
                    id="audit-legacy",
                    actor_user_id="admin-user",
                    action="contract.legacy_redaction",
                    target_type="contract",
                    target_id="legacy",
                    payload_json={
                        "message": "legacy raw learner message",
                        "nested": {
                            "api_key": "legacy-secret-key",
                            "prompt": "legacy raw prompt",
                        },
                    },
                )
            )

        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            logs = list_admin_audit_log_records(actor_user_id="admin-user", limit=10)

        encoded = str(logs[0].payload)
        self.assertIn("[redacted_key]", encoded)
        self.assertNotIn("message", encoded)
        self.assertNotIn("api_key", encoded)
        self.assertNotIn("prompt", encoded)
        self.assertNotIn("legacy raw learner message", encoded)
        self.assertNotIn("legacy-secret-key", encoded)
        self.assertNotIn("legacy raw prompt", encoded)

    def test_list_admin_audit_log_records_sanitizes_legacy_traceability_metadata(self) -> None:
        with self.session_scope() as session:
            session.add(
                AdminAuditLogModel(
                    id="audit-legacy-metadata",
                    actor_user_id="admin-user",
                    action="contract.api_key=legacy-secret",
                    target_type="contract legacy-secret",
                    target_id="/tmp/legacy-secret.json",
                    payload_json={},
                )
            )

        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            logs = list_admin_audit_log_records(actor_user_id="admin-user", limit=10)

        self.assertEqual(logs[0].action, "other")
        self.assertEqual(logs[0].target_type, "other")
        self.assertEqual(logs[0].target_id, "other")
        self.assertNotIn("legacy-secret", str(logs[0].model_dump()))

    def test_list_admin_audit_log_records_tolerates_legacy_non_object_payloads(self) -> None:
        with self.session_scope() as session:
            session.add(
                AdminAuditLogModel(
                    id="audit-legacy-list",
                    actor_user_id="admin-user",
                    action="contract.legacy_malformed_payload",
                    target_type="contract",
                    target_id="legacy",
                    payload_json=["message", {"api_key": "legacy-secret-key"}],
                )
            )

        with patch("app.infrastructure.db.repositories.admin_audit_logs.session_scope", self.session_scope):
            logs = list_admin_audit_log_records(actor_user_id="admin-user", limit=10)

        self.assertEqual(logs[0].payload, {})


if __name__ == "__main__":
    unittest.main()
