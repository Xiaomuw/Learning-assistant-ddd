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

from app.application.admin.service import rebuild_admin_notebook_knowledge_base
from app.application.errors import ValidationError
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary
from app.shared.schemas.contracts import NotebookKnowledgeGenerationResult


class AdminNotebookRebuildServiceTest(unittest.TestCase):
    def test_rebuild_admin_notebook_knowledge_base_uses_application_service_and_audits(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "knowledge_base:write"],
        )
        rebuild_result = NotebookKnowledgeGenerationResult(
            subject_id="data-structure",
            subject_name="数据结构与算法",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表"],
            message="ok",
        )

        with (
            patch("app.application.admin.service.rebuild_notebook_knowledge_base", return_value=rebuild_result) as mocked_rebuild,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = rebuild_admin_notebook_knowledge_base(
                actor=actor,
                subject_id="data-structure",
                source="builtin_seed",
            )

        self.assertEqual(result.subject_id, "data-structure")
        self.assertEqual(result.total_chunks, 3)
        mocked_rebuild.assert_called_once_with("data-structure")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="knowledge_base.rebuild",
            target_type="notebook",
            target_id="data-structure",
            payload={"source": "builtin_seed", "chapters": 1, "total_chunks": 3},
        )

    def test_rebuild_admin_notebook_rejects_unknown_source(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "knowledge_base:write"],
        )

        with self.assertRaises(ValidationError):
            rebuild_admin_notebook_knowledge_base(
                actor=actor,
                subject_id="data-structure",
                source="upload_archive",
            )

    def test_rebuild_admin_notebook_sanitizes_audit_subject_id(self) -> None:
        actor = AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "knowledge_base:write"],
        )
        rebuild_result = NotebookKnowledgeGenerationResult(
            subject_id="data-structure api_key=secret-token",
            subject_name="数据结构 api_key=secret-token",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表", "secret-token chapter"],
            message="ok api_key=secret-token",
        )

        with (
            patch("app.application.admin.service.rebuild_notebook_knowledge_base", return_value=rebuild_result),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = rebuild_admin_notebook_knowledge_base(
                actor=actor,
                subject_id="data-structure",
                source="builtin_seed",
            )

        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["source"], "builtin_seed")
        self.assertEqual(result.subject_id, "other")
        self.assertEqual(result.subject_name, "[redacted]")
        self.assertEqual(result.chapter_titles, ["线性表", "[redacted]"])
        self.assertEqual(result.message, "[redacted]")
        payload = result.model_dump()
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))


if __name__ == "__main__":
    unittest.main()
