from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.routing import APIRoute
from fastapi.testclient import TestClient

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.interfaces.api.admin import router as admin_router
from app.interfaces.api.admin import dependencies as admin_dependencies
from app.shared.schemas.contracts import AuthUserView


PATH_REPLACEMENTS = {
    "{graph_run_id}": "graph-run-1",
    "{job_id}": "chat-job-1",
    "{question_id}": "question-1",
    "{subject_id}": "data-structure",
    "{user_id}": "regular-user",
}

REQUEST_BODIES = {
    ("POST", "/admin/users/{user_id}/status"): {"status": "disabled"},
    ("POST", "/admin/users/{user_id}/mastery/re-evaluate"): {"subject_id": "data-structure"},
    ("POST", "/admin/notebooks/{subject_id}/knowledge/rebuild"): {"source": "builtin_seed"},
    ("POST", "/admin/questions/import"): {"items": []},
}


def _sample_path(path: str) -> str:
    result = path
    for marker, value in PATH_REPLACEMENTS.items():
        result = result.replace(marker, value)
    return result


class AdminRoutesAuthGuardTest(unittest.TestCase):
    def setUp(self) -> None:
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.app = app
        self.client = TestClient(app)

    def test_all_admin_routes_reject_missing_credentials(self) -> None:
        checked_routes: list[str] = []
        for route in admin_router.router.routes:
            if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
                continue
            for method in sorted((route.methods or set()) - {"HEAD", "OPTIONS"}):
                body = REQUEST_BODIES.get((method, route.path))
                response = self.client.request(
                    method,
                    f"/api{_sample_path(route.path)}",
                    json=body,
                )
                checked_routes.append(f"{method} {route.path}")
                self.assertIn(response.status_code, {401, 403}, f"{method} {route.path}")

        self.assertGreaterEqual(len(checked_routes), 20)

    def test_all_admin_routes_reject_authenticated_non_admin_user(self) -> None:
        ordinary_user = AuthUserView(
            id="ordinary-user",
            email="ordinary@example.com",
            display_name="普通用户",
            status="active",
        )
        self.app.dependency_overrides[admin_dependencies.require_current_user] = lambda: ordinary_user

        checked_routes: list[str] = []
        with patch("app.interfaces.api.admin.dependencies.get_admin_principal", return_value=None):
            for route in admin_router.router.routes:
                if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
                    continue
                for method in sorted((route.methods or set()) - {"HEAD", "OPTIONS"}):
                    body = REQUEST_BODIES.get((method, route.path))
                    response = self.client.request(
                        method,
                        f"/api{_sample_path(route.path)}",
                        json=body,
                    )
                    checked_routes.append(f"{method} {route.path}")
                    self.assertEqual(response.status_code, 403, f"{method} {route.path}")

        self.assertGreaterEqual(len(checked_routes), 20)


if __name__ == "__main__":
    unittest.main()
