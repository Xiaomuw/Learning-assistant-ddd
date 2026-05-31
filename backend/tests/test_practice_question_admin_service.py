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

from app.application.errors import NotFoundError, ValidationError
from app.application.practice.service import import_practice_question_items, retire_practice_question_item
from app.infrastructure.db.repositories.practice_questions import PracticeQuestionImportResult, PracticeQuestionValidationError, PracticeQuestionValidationIssue


class PracticeQuestionAdminServiceTest(unittest.TestCase):
    def test_import_practice_question_items_maps_repository_result(self) -> None:
        result = PracticeQuestionImportResult(total=2, inserted=1, updated=1, skipped=0)
        raw_items = [{"question_id": "q1"}, {"question_id": "q2"}]

        with patch("app.application.practice.service.import_practice_questions", return_value=result) as mocked_import:
            response = import_practice_question_items(
                raw_items=raw_items,
                on_conflict="upsert",
                source_file="admin.json",
            )

        self.assertEqual(response.as_dict(), {"total": 2, "inserted": 1, "updated": 1, "skipped": 0})
        mocked_import.assert_called_once_with(raw_items, on_conflict="upsert", source_file="admin.json")

    def test_import_practice_question_items_rejects_empty_or_invalid_payload(self) -> None:
        with self.assertRaises(ValidationError):
            import_practice_question_items(raw_items=[])

        issue = PracticeQuestionValidationIssue(index=1, question_id="q1", field="stem", message="不能为空")
        with patch(
            "app.application.practice.service.import_practice_questions",
            side_effect=PracticeQuestionValidationError([issue]),
        ):
            with self.assertRaises(ValidationError):
                import_practice_question_items(raw_items=[{"question_id": "q1"}])

    def test_retire_practice_question_item_deletes_existing_question(self) -> None:
        with (
            patch("app.application.practice.service.get_practice_question", return_value={"question_id": "q1"}) as mocked_get,
            patch("app.application.practice.service.delete_practice_question", return_value=True) as mocked_delete,
        ):
            result = retire_practice_question_item("q1")

        self.assertEqual(result, "q1")
        mocked_get.assert_called_once_with("q1")
        mocked_delete.assert_called_once_with("q1")

    def test_retire_practice_question_item_maps_missing_question(self) -> None:
        with patch("app.application.practice.service.get_practice_question", return_value=None):
            with self.assertRaises(NotFoundError):
                retire_practice_question_item("missing")


if __name__ == "__main__":
    unittest.main()
