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

from app.application.admin.service import (
    create_admin_notebook,
    delete_admin_notebook,
    generate_admin_notebook_knowledge_base,
    get_admin_notebook_status,
    update_admin_notebook,
)
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary
from app.shared.schemas.contracts import DeleteResult, NotebookKnowledgeGenerationResult, SubjectRecord


class AdminNotebookManagementServiceTest(unittest.TestCase):
    def _actor(self) -> AdminPrincipal:
        return AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "notebook:write", "knowledge_base:write"],
        )

    def test_create_admin_notebook_uses_notebook_service_and_audits(self) -> None:
        actor = self._actor()
        notebook = SubjectRecord(id="custom-notebook", name="自定义知识库", icon="N", description="管理员创建")

        with (
            patch("app.application.admin.service.create_managed_notebook", return_value=notebook) as mocked_create,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = create_admin_notebook(actor=actor, name="自定义知识库", icon="N", description="管理员创建")

        self.assertEqual(result.subject_id, "custom-notebook")
        mocked_create.assert_called_once_with(name="自定义知识库", icon="N", description="管理员创建")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="notebook.create",
            target_type="notebook",
            target_id="custom-notebook",
            payload={"name_chars": 6, "description_chars": 5, "has_icon": True},
        )

    def test_create_admin_notebook_audit_payload_omits_raw_business_text(self) -> None:
        actor = self._actor()
        notebook = SubjectRecord(id="custom-notebook", name="secret-token 知识库", icon="N", description="api_key=secret")

        with (
            patch("app.application.admin.service.create_managed_notebook", return_value=notebook),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            create_admin_notebook(actor=actor, name="secret-token 知识库", icon="N", description="api_key=secret")

        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload, {"name_chars": 16, "description_chars": 14, "has_icon": True})
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))

    def test_create_admin_notebook_sanitizes_response_and_audit_target(self) -> None:
        actor = self._actor()
        notebook = SubjectRecord(
            id="custom-notebook api_key=secret-token",
            name="secret-token 知识库",
            icon="api_key",
            description="api_key=secret",
        )

        with (
            patch("app.application.admin.service.create_managed_notebook", return_value=notebook),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = create_admin_notebook(actor=actor, name="secret-token 知识库", icon="api_key", description="api_key=secret")

        self.assertEqual(result.subject_id, "other")
        self.assertEqual(result.name, "[redacted]")
        self.assertEqual(result.icon, "[redacted]")
        self.assertEqual(result.description, "[redacted]")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        payload = result.model_dump()
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))

    def test_update_admin_notebook_uses_notebook_service_and_audits(self) -> None:
        actor = self._actor()
        notebook = SubjectRecord(id="custom-notebook", name="更新知识库", icon="U", description="管理员更新")

        with (
            patch("app.application.admin.service.update_managed_notebook", return_value=notebook) as mocked_update,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = update_admin_notebook(
                actor=actor,
                subject_id="custom-notebook",
                name="更新知识库",
                icon="U",
                description="管理员更新",
            )

        self.assertEqual(result.name, "更新知识库")
        mocked_update.assert_called_once_with(
            subject_id="custom-notebook",
            name="更新知识库",
            icon="U",
            description="管理员更新",
        )
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="notebook.update",
            target_type="notebook",
            target_id="custom-notebook",
            payload={"name_chars": 5, "description_chars": 5, "has_icon": True},
        )

    def test_update_admin_notebook_sanitizes_response_and_audit_target(self) -> None:
        actor = self._actor()
        notebook = SubjectRecord(
            id="custom-notebook api_key=secret-token",
            name="secret-token 知识库",
            icon="api_key",
            description="api_key=secret",
        )

        with (
            patch("app.application.admin.service.update_managed_notebook", return_value=notebook) as mocked_update,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = update_admin_notebook(
                actor=actor,
                subject_id="custom-notebook api_key=secret-token",
                name="secret-token 知识库",
                icon="api_key",
                description="api_key=secret",
            )

        mocked_update.assert_called_once_with(
            subject_id="custom-notebook api_key=secret-token",
            name="secret-token 知识库",
            icon="api_key",
            description="api_key=secret",
        )
        self.assertEqual(result.subject_id, "other")
        self.assertEqual(result.name, "[redacted]")
        self.assertEqual(result.icon, "[redacted]")
        self.assertEqual(result.description, "[redacted]")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        payload = result.model_dump()
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))

    def test_delete_admin_notebook_uses_notebook_service_and_audits(self) -> None:
        actor = self._actor()

        with (
            patch("app.application.admin.service.delete_managed_notebook", return_value=DeleteResult(message="deleted")) as mocked_delete,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = delete_admin_notebook(actor=actor, subject_id="custom-notebook")

        self.assertTrue(result.deleted)
        self.assertEqual(result.message, "deleted")
        mocked_delete.assert_called_once_with("custom-notebook")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="notebook.delete",
            target_type="notebook",
            target_id="custom-notebook",
            payload={},
        )

    def test_delete_admin_notebook_sanitizes_response_and_audit_target(self) -> None:
        actor = self._actor()

        with (
            patch(
                "app.application.admin.service.delete_managed_notebook",
                return_value=DeleteResult(message="deleted api_key=secret-token"),
            ) as mocked_delete,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = delete_admin_notebook(actor=actor, subject_id="custom-notebook api_key=secret-token")

        self.assertEqual(result.subject_id, "other")
        self.assertEqual(result.message, "[redacted]")
        mocked_delete.assert_called_once_with("custom-notebook api_key=secret-token")
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        self.assertNotIn("api_key", str(result.model_dump()))
        self.assertNotIn("secret-token", str(mocked_audit.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_audit.call_args.kwargs))

    def test_generate_admin_notebook_knowledge_base_uses_notebook_service_and_audits(self) -> None:
        actor = self._actor()
        generation = NotebookKnowledgeGenerationResult(
            subject_id="data-structure",
            subject_name="数据结构与算法",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表"],
            message="ok",
        )

        with (
            patch("app.application.admin.service.generate_managed_notebook_knowledge_base", return_value=generation) as mocked_generate,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = generate_admin_notebook_knowledge_base(actor=actor, subject_id="data-structure")

        self.assertEqual(result.total_chunks, 3)
        mocked_generate.assert_called_once_with("data-structure")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="knowledge_base.generate",
            target_type="notebook",
            target_id="data-structure",
            payload={"subject_id": "data-structure"},
        )

    def test_generate_admin_notebook_knowledge_base_sanitizes_audit_subject_id(self) -> None:
        actor = self._actor()
        generation = NotebookKnowledgeGenerationResult(
            subject_id="data-structure api_key=secret-token",
            subject_name="数据结构 api_key=secret-token",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表", "secret-token chapter"],
            message="ok api_key=secret-token",
        )

        with (
            patch("app.application.admin.service.generate_managed_notebook_knowledge_base", return_value=generation),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = generate_admin_notebook_knowledge_base(actor=actor, subject_id="data-structure")

        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["subject_id"], "other")
        self.assertEqual(result.subject_id, "other")
        self.assertEqual(result.subject_name, "[redacted]")
        self.assertEqual(result.chapter_titles, ["线性表", "[redacted]"])
        self.assertEqual(result.message, "[redacted]")
        payload = result.model_dump()
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))

    def test_get_admin_notebook_status_sanitizes_health_labels(self) -> None:
        notebook = SubjectRecord(id="data-structure", name="数据结构 api_key=secret-token", icon="api_key", description="secret-token 描述")
        status = type(
            "Status",
            (),
            {
                "model_dump": lambda self: {
                    "subject_id": "data-structure api_key=secret-token",
                    "collection_name": "/tmp/collection-secret-token",
                    "embedding_model_error": "bad api_key secret-token",
                    "schema_issues": [
                        "missing_custom_id",
                        "secret api_key=secret-token",
                        "missing_custom_id",
                    ],
                    "coverage_level": "ready api_key=secret-token",
                    "missing_doc_types": [
                        "pdf",
                        "url api_key=secret-token",
                    ],
                    "suggested_actions": ["请补充 PDF 或 URL", "secret-token action"],
                }
            },
        )()

        with (
            patch("app.application.admin.service.get_notebook", return_value=notebook),
            patch("app.application.admin.service.get_knowledge_status", return_value=status),
        ):
            result = get_admin_notebook_status("data-structure")

        payload = result.model_dump()
        self.assertEqual(payload["subject_id"], "other")
        self.assertEqual(payload["name"], "[redacted]")
        self.assertEqual(payload["icon"], "[redacted]")
        self.assertEqual(payload["description"], "[redacted]")
        self.assertEqual(payload["collection_name"], "other")
        self.assertEqual(payload["embedding_model_error"], "[redacted]")
        self.assertEqual(payload["schema_issues"], ["missing_custom_id", "other"])
        self.assertEqual(payload["coverage_level"], "other")
        self.assertEqual(payload["missing_doc_types"], ["pdf", "other"])
        self.assertEqual(payload["suggested_actions"], ["请补充 PDF 或 URL", "[redacted]"])
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))


if __name__ == "__main__":
    unittest.main()
