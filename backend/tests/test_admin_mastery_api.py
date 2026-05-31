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
    AdminMasteryReevaluationResponse,
    AdminPrincipal,
    AdminUserSummary,
)


class AdminMasteryApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="ops_admin",
            permissions=["admin:read", "mastery:write"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.app = app
        self.client = TestClient(app)

    def test_re_evaluate_mastery_requires_mastery_write_permission(self) -> None:
        response = self.client.post("/api/admin/users/u1/mastery/re-evaluate", json={"subject_id": "network"})

        self.assertIn(response.status_code, {401, 403})

    def test_re_evaluate_mastery_calls_admin_service(self) -> None:
        self.app.dependency_overrides[admin_router.require_mastery_write_admin] = lambda: self.admin
        response_payload = AdminMasteryReevaluationResponse(
            user_id="u1",
            subject_id="network",
            run_id="admin-mastery:1",
            updated_count=2,
            snapshot_count=2,
            consumed_signal_count=3,
            warning_count=0,
            message="掌握度重评估已触发",
        )

        with patch("app.interfaces.api.admin.router.re_evaluate_admin_mastery", return_value=response_payload) as mocked:
            response = self.client.post("/api/admin/users/u1/mastery/re-evaluate", json={"subject_id": "network"})

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["updated_count"], 2)
        self.assertNotIn("question", str(response.json()))
        mocked.assert_called_once_with(
            actor=self.admin,
            user_id="u1",
            subject_id="network",
        )

    def test_re_evaluate_mastery_maps_validation_error(self) -> None:
        self.app.dependency_overrides[admin_router.require_mastery_write_admin] = lambda: self.admin
        with patch(
            "app.interfaces.api.admin.router.re_evaluate_admin_mastery",
            side_effect=ValidationError("user_id 不能为空"),
        ):
            response = self.client.post("/api/admin/users/u1/mastery/re-evaluate", json={"subject_id": "network"})

        self.assertEqual(response.status_code, 400)
        self.assertIn("不能为空", response.json()["detail"])


if __name__ == "__main__":
    unittest.main()

