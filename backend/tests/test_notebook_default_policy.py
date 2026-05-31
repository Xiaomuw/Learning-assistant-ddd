from __future__ import annotations

import unittest
import os
import sys
from pathlib import Path
from unittest.mock import patch

os.environ.setdefault("DATABASE_URL", "postgresql+psycopg://test:test@127.0.0.1:5432/test")
os.environ.setdefault("JWT_SECRET_KEY", "test-secret-for-unit-tests")

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from app.application.errors import ForbiddenError
from app.application.notebooks import service
from app.shared.schemas.contracts import NotebookKnowledgeGenerationResult, SubjectRecord
from app.shared.schemas.subject import CANONICAL_SUBJECT_IDS, DEFAULT_SUBJECT_ID


def _subject(subject_id: str, name: str) -> SubjectRecord:
    return SubjectRecord(id=subject_id, name=name, icon="📚", description="")


class NotebookDefaultPolicyTest(unittest.TestCase):
    def test_regular_users_cannot_create_or_modify_default_notebooks(self) -> None:
        blocked_calls = [
            lambda: service.create_notebook("自定义知识库"),
            lambda: service.update_notebook("computer-network", "新名称"),
            lambda: service.delete_notebook("computer-network"),
            lambda: service.generate_notebook_knowledge_base("computer-network"),
        ]

        for call in blocked_calls:
            with self.subTest(call=call):
                with self.assertRaises(ForbiddenError):
                    call()

    def test_list_notebooks_only_returns_four_canonical_notebooks(self) -> None:
        records = [
            _subject("computer-network", "计算机网络"),
            _subject("data-structure", "数据结构与算法"),
            _subject("general", "通用知识"),
            _subject("database", "数据库原理"),
            _subject("computer-organization", "计算机组成原理"),
            _subject("operating-system", "操作系统原理"),
        ]

        with (
            patch("app.application.notebooks.service.list_subject_records", return_value=records),
            patch("app.application.notebooks.service.count_notebook_documents", return_value=0),
        ):
            notebooks = service.list_notebooks()

        self.assertEqual([item.id for item in notebooks], list(CANONICAL_SUBJECT_IDS))
        self.assertNotIn("general", [item.id for item in notebooks])
        self.assertNotIn("database", [item.id for item in notebooks])

    def test_list_managed_notebooks_returns_all_notebook_records(self) -> None:
        records = [
            _subject("data-structure", "数据结构与算法"),
            _subject("general", "通用知识"),
            _subject("custom-notebook", "管理员知识库"),
        ]

        with (
            patch("app.application.notebooks.service.list_subject_records", return_value=records),
            patch("app.application.notebooks.service.count_notebook_documents", return_value=0),
        ):
            notebooks = service.list_managed_notebooks()

        self.assertEqual([item.id for item in notebooks], ["data-structure", "general", "custom-notebook"])

    def test_managed_create_notebook_uses_subject_repository(self) -> None:
        created = _subject("custom-notebook", "管理员知识库")

        with patch("app.application.notebooks.service.create_subject_record", return_value=created) as create_subject:
            result = service.create_managed_notebook(" 管理员知识库 ", icon="N", description="运维创建")

        self.assertEqual(result.id, "custom-notebook")
        create_subject.assert_called_once_with(name="管理员知识库", icon="N", description="运维创建")

    def test_managed_update_notebook_uses_subject_repository(self) -> None:
        current = _subject("custom-notebook", "管理员知识库")
        updated = SubjectRecord(id="custom-notebook", name="更新知识库", icon="U", description="运维更新")

        with (
            patch("app.application.notebooks.service.get_subject_record", return_value=current),
            patch("app.application.notebooks.service.update_subject_record", return_value=updated) as update_subject,
        ):
            result = service.update_managed_notebook("custom-notebook", " 更新知识库 ", icon="U", description="运维更新")

        self.assertEqual(result.name, "更新知识库")
        update_subject.assert_called_once_with(
            subject_id="custom-notebook",
            name="更新知识库",
            icon="U",
            description="运维更新",
        )

    def test_managed_delete_notebook_deletes_knowledge_base_then_subject(self) -> None:
        current = _subject("custom-notebook", "管理员知识库")

        with (
            patch("app.application.notebooks.service.get_subject_record", return_value=current),
            patch("app.application.notebooks.service.delete_notebook_knowledge_base") as delete_knowledge_base,
            patch("app.application.notebooks.service.delete_subject_record", return_value=current) as delete_subject,
        ):
            result = service.delete_managed_notebook("custom-notebook")

        self.assertEqual(result.message, "已删除 notebook（学科: custom-notebook）")
        delete_knowledge_base.assert_called_once_with("custom-notebook")
        delete_subject.assert_called_once_with("custom-notebook")

    def test_managed_generate_notebook_knowledge_base_reuses_rebuild_path(self) -> None:
        generation = NotebookKnowledgeGenerationResult(
            subject_id="data-structure",
            subject_name="数据结构与算法",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表"],
            message="ok",
        )

        with patch("app.application.notebooks.service.rebuild_notebook_knowledge_base", return_value=generation) as rebuild:
            result = service.generate_managed_notebook_knowledge_base("data-structure")

        self.assertEqual(result.total_chunks, 3)
        rebuild.assert_called_once_with("data-structure")

    def test_legacy_general_notebook_request_normalizes_to_default(self) -> None:
        default_record = _subject(DEFAULT_SUBJECT_ID, "数据结构与算法")

        with (
            patch("app.application.notebooks.service.get_subject_record", return_value=default_record) as get_subject,
            patch("app.application.notebooks.service.count_notebook_documents", return_value=0),
        ):
            notebook = service.get_notebook("general")

        self.assertEqual(notebook.id, DEFAULT_SUBJECT_ID)
        get_subject.assert_called_once_with(DEFAULT_SUBJECT_ID)


if __name__ == "__main__":
    unittest.main()
