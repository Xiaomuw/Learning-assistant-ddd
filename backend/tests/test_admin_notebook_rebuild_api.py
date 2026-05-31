from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.errors import ValidationError
from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import (
    AdminNotebookDeleteResponse,
    AdminNotebookKnowledgeGenerateResponse,
    AdminNotebookMutationResponse,
    AdminNotebookRebuildResponse,
    AdminPrincipal,
    AdminUserSummary,
)


class AdminNotebookRebuildApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="ops_admin",
            permissions=["admin:read", "knowledge_base:write", "notebook:write"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.app = app
        self.client = TestClient(app)

    def test_rebuild_notebook_requires_knowledge_base_write_permission(self) -> None:
        response = self.client.post(
            "/api/admin/notebooks/data-structure/knowledge/rebuild",
            json={"source": "builtin_seed"},
        )

        self.assertIn(response.status_code, {401, 403})

    def test_rebuild_notebook_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_knowledge_base_write_admin] = lambda: self.admin
        response_payload = AdminNotebookRebuildResponse(
            subject_id="data-structure",
            subject_name="数据结构与算法",
            rebuild_source="builtin_seed",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表"],
            message="ok",
        )

        with patch(
            "app.interfaces.api.admin.router.rebuild_admin_notebook_knowledge_base",
            return_value=response_payload,
        ) as mocked_rebuild:
            response = self.client.post(
                "/api/admin/notebooks/data-structure/knowledge/rebuild",
                json={"source": "builtin_seed"},
            )

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["total_chunks"], 3)
        mocked_rebuild.assert_called_once_with(
            actor=self.admin,
            subject_id="data-structure",
            source="builtin_seed",
        )
        self.assertNotIn("content_text", str(response.json()))
        self.assertNotIn("embedding", str(response.json()).lower())

    def test_rebuild_notebook_maps_validation_error(self) -> None:
        self.app.dependency_overrides[admin_router.require_knowledge_base_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.rebuild_admin_notebook_knowledge_base",
            side_effect=ValidationError("当前仅支持使用 builtin_seed 重建 notebook 知识库"),
        ):
            response = self.client.post(
                "/api/admin/notebooks/data-structure/knowledge/rebuild",
                json={"source": "archive"},
            )

        self.assertEqual(response.status_code, 400)
        self.assertIn("builtin_seed", response.json()["detail"])

    def test_create_update_delete_and_generate_notebook_call_admin_services(self) -> None:
        self.app.dependency_overrides[admin_router.require_notebook_write_admin] = lambda: self.admin
        self.app.dependency_overrides[admin_router.require_knowledge_base_write_admin] = lambda: self.admin

        with patch(
            "app.interfaces.api.admin.router.create_admin_notebook",
            return_value=AdminNotebookMutationResponse(
                subject_id="custom-notebook",
                name="自定义知识库",
                icon="N",
                description="管理员创建",
            ),
        ) as mocked_create:
            create_response = self.client.post(
                "/api/admin/notebooks",
                json={"name": "自定义知识库", "icon": "N", "description": "管理员创建"},
            )
        self.assertEqual(create_response.status_code, 201)
        self.assertEqual(create_response.json()["subject_id"], "custom-notebook")
        mocked_create.assert_called_once_with(
            actor=self.admin,
            name="自定义知识库",
            icon="N",
            description="管理员创建",
        )

        with patch(
            "app.interfaces.api.admin.router.update_admin_notebook",
            return_value=AdminNotebookMutationResponse(
                subject_id="custom-notebook",
                name="更新知识库",
                icon="U",
                description="管理员更新",
            ),
        ) as mocked_update:
            update_response = self.client.put(
                "/api/admin/notebooks/custom-notebook",
                json={"name": "更新知识库", "icon": "U", "description": "管理员更新"},
            )
        self.assertEqual(update_response.status_code, 200)
        self.assertEqual(update_response.json()["name"], "更新知识库")
        mocked_update.assert_called_once_with(
            actor=self.admin,
            subject_id="custom-notebook",
            name="更新知识库",
            icon="U",
            description="管理员更新",
        )

        with patch(
            "app.interfaces.api.admin.router.delete_admin_notebook",
            return_value=AdminNotebookDeleteResponse(subject_id="custom-notebook", deleted=True, message="deleted"),
        ) as mocked_delete:
            delete_response = self.client.delete("/api/admin/notebooks/custom-notebook")
        self.assertEqual(delete_response.status_code, 200)
        self.assertTrue(delete_response.json()["deleted"])
        mocked_delete.assert_called_once_with(actor=self.admin, subject_id="custom-notebook")

        with patch(
            "app.interfaces.api.admin.router.generate_admin_notebook_knowledge_base",
            return_value=AdminNotebookKnowledgeGenerateResponse(
                subject_id="custom-notebook",
                subject_name="自定义知识库",
                chapters=1,
                total_chunks=2,
                chapter_titles=["intro"],
                message="ok",
            ),
        ) as mocked_generate:
            generate_response = self.client.post("/api/admin/notebooks/custom-notebook/knowledge/generate")
        self.assertEqual(generate_response.status_code, 200)
        self.assertEqual(generate_response.json()["total_chunks"], 2)
        mocked_generate.assert_called_once_with(actor=self.admin, subject_id="custom-notebook")


if __name__ == "__main__":
    unittest.main()
