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

from app.application.errors import NotFoundError
from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import (
    AdminNotebookKnowledgeStatus,
    AdminNotebookStatusListResponse,
    AdminPrincipal,
    AdminUserSummary,
)


class AdminNotebooksApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="support_admin",
            permissions=["admin:read"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        app.dependency_overrides[admin_router.require_admin_read] = lambda: self.admin
        self.client = TestClient(app)

    def test_list_notebook_statuses_contract(self) -> None:
        response_payload = AdminNotebookStatusListResponse(
            total=1,
            notebooks=[
                AdminNotebookKnowledgeStatus(
                    subject_id="data-structure",
                    name="数据结构与算法",
                    icon="T",
                    collection_name="learning_data-structure",
                    doc_count=12,
                    pgvector_ready=True,
                    embedding_ready=True,
                    retrieval_ready=True,
                    coverage_level="ready",
                    coverage_score=90,
                )
            ],
        )

        with patch("app.interfaces.api.admin.router.list_admin_notebook_statuses", return_value=response_payload) as mocked_list:
            response = self.client.get("/api/admin/notebooks?user_id=u1")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["total"], 1)
        self.assertEqual(payload["notebooks"][0]["subject_id"], "data-structure")
        mocked_list.assert_called_once_with(user_id="u1")
        self.assertNotIn("embedding_profile", str(payload))
        self.assertNotIn("content_text", str(payload))

    def test_get_notebook_status_maps_not_found(self) -> None:
        with patch(
            "app.interfaces.api.admin.router.get_admin_notebook_status",
            side_effect=NotFoundError("知识库 'missing' 不存在"),
        ):
            response = self.client.get("/api/admin/notebooks/missing/knowledge/status")

        self.assertEqual(response.status_code, 404)
        self.assertIn("missing", response.json()["detail"])

    def test_get_notebook_status_contract_redacts_embedding_errors(self) -> None:
        response_payload = AdminNotebookKnowledgeStatus(
            subject_id="data-structure",
            name="数据结构与算法",
            collection_name="learning_data-structure",
            embedding_model_ready=False,
            embedding_model_error="[redacted]",
            schema_ready=True,
            index_ready=True,
        )

        with patch("app.interfaces.api.admin.router.get_admin_notebook_status", return_value=response_payload) as mocked_get:
            response = self.client.get("/api/admin/notebooks/data-structure/knowledge/status?user_id=u1")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["embedding_model_error"], "[redacted]")
        self.assertNotIn("secret-token", str(payload))
        mocked_get.assert_called_once_with("data-structure", user_id="u1")


if __name__ == "__main__":
    unittest.main()
