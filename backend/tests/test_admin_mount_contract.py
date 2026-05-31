from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

from fastapi.routing import APIRoute

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.main import app


class AdminMountContractTest(unittest.TestCase):
    def test_admin_routes_are_registered_under_api_admin_prefix(self) -> None:
        paths = {
            route.path
            for route in app.routes
            if isinstance(route, APIRoute) and route.path.startswith("/api/admin/")
        }

        self.assertIn("/api/admin/me", paths)
        self.assertIn("/api/admin/dashboard", paths)
        self.assertIn("/api/admin/audit-logs", paths)
        self.assertIn("/api/admin/users/{user_id}/status", paths)
        self.assertIn("/api/admin/questions/{question_id}/retire", paths)
        self.assertGreaterEqual(len(paths), 20)

    def test_admin_routes_are_not_registered_without_api_prefix(self) -> None:
        paths = {
            route.path
            for route in app.routes
            if isinstance(route, APIRoute) and route.path.startswith("/admin/")
        }

        self.assertEqual(paths, set())

    def test_mounted_admin_routes_stay_out_of_runtime_openapi_schema(self) -> None:
        schema = app.openapi()
        admin_schema_paths = [path for path in schema.get("paths", {}) if path.startswith("/api/admin/")]

        self.assertEqual(admin_schema_paths, [])


if __name__ == "__main__":
    unittest.main()

