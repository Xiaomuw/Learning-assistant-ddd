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

from app.application.admin.service import import_admin_practice_questions, retire_admin_practice_question
from app.infrastructure.db.repositories.practice_questions import PracticeQuestionImportResult
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary


class AdminQuestionsServiceTest(unittest.TestCase):
    def _actor(self) -> AdminPrincipal:
        return AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "question:write"],
        )

    def test_import_admin_practice_questions_audits_counts_without_raw_items(self) -> None:
        actor = self._actor()
        result = PracticeQuestionImportResult(total=2, inserted=1, updated=1, skipped=0)
        raw_items = [{"question_id": "q1", "stem": "敏感题干"}, {"question_id": "q2", "stem": "另一个题干"}]

        with (
            patch("app.application.admin.service.import_practice_question_items", return_value=result) as mocked_import,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            response = import_admin_practice_questions(
                actor=actor,
                items=raw_items,
                on_conflict="upsert",
                source_file="admin.json",
            )

        self.assertEqual(response.total, 2)
        self.assertEqual(response.inserted, 1)
        mocked_import.assert_called_once_with(raw_items=raw_items, on_conflict="upsert", source_file="admin.json")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="question.import",
            target_type="practice_question",
            target_id="other",
            payload={
                "source_file": "other",
                "on_conflict": "upsert",
                "total": 2,
                "inserted": 1,
                "updated": 1,
                "skipped": 0,
            },
        )
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertNotIn("items", audit_payload)
        self.assertNotIn("raw_items", audit_payload)
        self.assertNotIn("stem", str(audit_payload))
        self.assertNotIn("敏感题干", str(audit_payload))
        self.assertNotIn("另一个题干", str(audit_payload))
        self.assertNotIn("admin.json", str(audit_payload))

    def test_import_admin_practice_questions_sanitizes_audit_source_and_conflict_labels(self) -> None:
        actor = self._actor()
        result = PracticeQuestionImportResult(total=1, inserted=1, updated=0, skipped=0)

        with (
            patch("app.application.admin.service.import_practice_question_items", return_value=result),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            response = import_admin_practice_questions(
                actor=actor,
                items=[{"question_id": "q1", "stem": "敏感题干"}],
                on_conflict="upsert api_key",
                source_file="/tmp/import-secret-token.json",
            )

        self.assertEqual(response.inserted, 1)
        mocked_audit.assert_called_once()
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["source_file"], "other")
        self.assertEqual(audit_payload["on_conflict"], "other")
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))
        self.assertNotIn("敏感题干", str(audit_payload))

    def test_retire_admin_practice_question_audits_question_id(self) -> None:
        actor = self._actor()

        with (
            patch("app.application.admin.service.retire_practice_question_item", return_value="q1") as mocked_retire,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            response = retire_admin_practice_question(actor=actor, question_id="q1")

        self.assertTrue(response.retired)
        self.assertEqual(response.question_id, "q1")
        mocked_retire.assert_called_once_with("q1")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="question.retire",
            target_type="practice_question",
            target_id="q1",
            payload={},
        )

    def test_retire_admin_practice_question_sanitizes_response_and_audit_target(self) -> None:
        actor = self._actor()

        with (
            patch("app.application.admin.service.retire_practice_question_item", return_value="q1 api_key=secret-token") as mocked_retire,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            response = retire_admin_practice_question(actor=actor, question_id="q1 api_key=secret-token")

        mocked_retire.assert_called_once_with("q1 api_key=secret-token")
        self.assertEqual(response.question_id, "other")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        self.assertNotIn("secret-token", str(response.model_dump()))
        self.assertNotIn("api_key", str(response.model_dump()))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))


if __name__ == "__main__":
    unittest.main()
