from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.notebooks.service import rebuild_notebook_knowledge_base
from app.application.errors import ValidationError
from app.shared.schemas.contracts import SubjectRecord


class NotebookRebuildServiceTest(unittest.TestCase):
    def test_rebuild_uses_notebook_knowledge_base_gateway(self) -> None:
        subject = SubjectRecord(
            id="data-structure",
            name="数据结构与算法",
            icon="T",
            description="",
        )
        seed_payload = (
            ["chapter text"],
            [
                {
                    "subject_id": "data-structure",
                    "doc_type": "chapter",
                    "source_id": "seed:data-structure:linear",
                    "chapter": "线性表",
                }
            ],
        )
        summary = SimpleNamespace(inserted_chunks=3, mapped_chunks=3, unmapped_chunks=0)

        with (
            patch("app.application.notebooks.service.get_subject_record", return_value=subject),
            patch("app.application.notebooks.service.build_builtin_seed_payload", return_value=seed_payload) as mocked_seed,
            patch("app.application.notebooks.service.delete_notebook_knowledge_base") as mocked_delete,
            patch("app.application.notebooks.service.ingest_notebook_documents_with_summary", return_value=summary) as mocked_ingest,
        ):
            result = rebuild_notebook_knowledge_base("data-structure")

        self.assertEqual(result.subject_id, "data-structure")
        self.assertEqual(result.total_chunks, 3)
        self.assertEqual(result.chapter_titles, ["线性表"])
        mocked_seed.assert_called_once_with("data-structure")
        mocked_delete.assert_called_once_with("data-structure")
        mocked_ingest.assert_called_once_with(
            subject_id="data-structure",
            user_id=None,
            texts=["chapter text"],
            metadatas=seed_payload[1],
        )

    def test_rebuild_rejects_notebook_without_seed_content(self) -> None:
        subject = SubjectRecord(
            id="custom",
            name="Custom",
            icon="T",
            description="",
        )

        with (
            patch("app.application.notebooks.service.get_subject_record", return_value=subject),
            patch("app.application.notebooks.service.build_builtin_seed_payload", return_value=([], [])),
        ):
            with self.assertRaises(ValidationError):
                rebuild_notebook_knowledge_base("custom")


if __name__ == "__main__":
    unittest.main()
