from __future__ import annotations

import importlib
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

from tests.postgres_test_utils import TemporaryPostgresSchema


class SubjectsAdminApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.db_schema = TemporaryPostgresSchema()
        self.db_schema.__enter__()
        self.db_schema.configure_env()
        os.environ["JWT_SECRET_KEY"] = "test-secret-key-with-32-byte-length"

        for module_name in [
            "app.application.admin.service",
            "app.infrastructure.db.repositories.admin_roles",
            "app.infrastructure.db.repositories.bootstrap",
            "app.infrastructure.db.models",
            "app.infrastructure.db.database",
            "app.interfaces.api.admin.dependencies",
            "app.interfaces.api.subjects",
            "app.interfaces.auth.dependencies",
        ]:
            sys.modules.pop(module_name, None)

        importlib.import_module("app.infrastructure.db.database").ensure_postgres_extensions()
        importlib.import_module("app.infrastructure.db.models")
        importlib.import_module("app.infrastructure.db.repositories.bootstrap").init_database()

        self.subjects_module = importlib.import_module("app.interfaces.api.subjects")
        self.auth_dependencies = importlib.import_module("app.interfaces.auth.dependencies")
        self.contracts = importlib.import_module("app.shared.schemas.contracts")
        self.admin_schemas = importlib.import_module("app.shared.schemas.admin")

        self.current_user = self.contracts.AuthUserView(
            id="normal-user",
            email="normal@example.com",
            display_name="普通用户",
            status="active",
        )

        app = FastAPI()
        app.include_router(self.subjects_module.router, prefix="/api")
        app.dependency_overrides[self.auth_dependencies.require_current_user] = lambda: self.current_user
        self.app = app
        self.client = TestClient(app)

    def tearDown(self) -> None:
        self.db_schema.__exit__(None, None, None)

    def _admin_principal(self, permissions: list[str]):
        return self.admin_schemas.AdminPrincipal(
            user=self.admin_schemas.AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="super_admin",
            permissions=permissions,
        )

    def test_authenticated_non_admin_cannot_call_notebook_write_routes(self) -> None:
        cases = [
            ("post", "/api/notebooks", {"name": "自定义知识库"}),
            ("put", "/api/notebooks/data-structure", {"name": "数据结构", "icon": "T", "description": ""}),
            ("delete", "/api/notebooks/data-structure", None),
            ("post", "/api/notebooks/data-structure/generate", None),
        ]

        for method, path, body in cases:
            with self.subTest(path=path):
                request = getattr(self.client, method)
                response = request(path, json=body) if body is not None else request(path)

            self.assertEqual(response.status_code, 403)
            self.assertEqual(response.json()["detail"], "需要管理员权限")

    def test_notebook_create_requires_notebook_write_and_audits_success(self) -> None:
        admin = self._admin_principal(["admin:read", "notebook:write"])
        self.app.dependency_overrides[self.subjects_module.require_notebook_write_admin] = lambda: admin
        subject = self.admin_schemas.AdminNotebookMutationResponse(
            subject_id="custom-notebook",
            name="自定义知识库",
            icon="T",
            description="管理员创建",
        )

        with (
            patch("app.interfaces.api.subjects.create_admin_notebook", return_value=subject) as mocked_create,
        ):
            response = self.client.post(
                "/api/notebooks",
                json={"name": "自定义知识库", "icon": "T", "description": "管理员创建"},
            )

        self.assertEqual(response.status_code, 201)
        self.assertEqual(response.json()["id"], "custom-notebook")
        mocked_create.assert_called_once_with(
            actor=admin,
            name="自定义知识库",
            icon="T",
            description="管理员创建",
        )

    def test_knowledge_generation_requires_kb_write_and_audits_success(self) -> None:
        admin = self._admin_principal(["admin:read", "knowledge_base:write"])
        self.app.dependency_overrides[self.subjects_module.require_knowledge_base_write_admin] = lambda: admin
        result = self.admin_schemas.AdminNotebookKnowledgeGenerateResponse(
            subject_id="data-structure",
            subject_name="数据结构与算法",
            chapters=1,
            total_chunks=3,
            chapter_titles=["线性表"],
            message="ok",
        )

        with (
            patch("app.interfaces.api.subjects.generate_admin_notebook_knowledge_base", return_value=result) as mocked_generate,
        ):
            response = self.client.post("/api/notebooks/data-structure/generate")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["subject_id"], "data-structure")
        mocked_generate.assert_called_once_with(actor=admin, subject_id="data-structure")


if __name__ == "__main__":
    unittest.main()
