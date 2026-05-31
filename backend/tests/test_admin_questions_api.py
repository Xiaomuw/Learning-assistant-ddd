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
    AdminPrincipal,
    AdminQuestionImportResponse,
    AdminQuestionRetireResponse,
    AdminUserSummary,
)


class AdminQuestionsApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="ops_admin",
            permissions=["admin:read", "question:write"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.app = app
        self.client = TestClient(app)

    def test_import_questions_requires_question_write_permission(self) -> None:
        response = self.client.post("/api/admin/questions/import", json={"items": []})

        self.assertIn(response.status_code, {401, 403})

    def test_import_questions_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_question_write_admin] = lambda: self.admin
        response_payload = AdminQuestionImportResponse(total=1, inserted=1, updated=0, skipped=0, message="题目导入完成")
        raw_items = [{"question_id": "q1", "stem": "敏感题干"}]

        with patch("app.interfaces.api.admin.router.import_admin_practice_questions", return_value=response_payload) as mocked_import:
            response = self.client.post(
                "/api/admin/questions/import",
                json={"items": raw_items, "on_conflict": "skip", "source_file": "admin.json"},
            )

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["inserted"], 1)
        mocked_import.assert_called_once_with(
            actor=self.admin,
            items=raw_items,
            on_conflict="skip",
            source_file="admin.json",
        )
        self.assertNotIn("敏感题干", str(response.json()))

    def test_import_questions_maps_validation_error(self) -> None:
        self.app.dependency_overrides[admin_router.require_question_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.import_admin_practice_questions",
            side_effect=ValidationError("导入题目不能为空"),
        ):
            response = self.client.post("/api/admin/questions/import", json={"items": []})

        self.assertEqual(response.status_code, 400)
        self.assertIn("不能为空", response.json()["detail"])

    def test_retire_question_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_question_write_admin] = lambda: self.admin
        response_payload = AdminQuestionRetireResponse(question_id="q1", retired=True, message="题目已下架")

        with patch("app.interfaces.api.admin.router.retire_admin_practice_question", return_value=response_payload) as mocked_retire:
            response = self.client.post("/api/admin/questions/q1/retire")

        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.json()["retired"])
        mocked_retire.assert_called_once_with(actor=self.admin, question_id="q1")


if __name__ == "__main__":
    unittest.main()
