from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.interfaces.api.admin import router as admin_router


class AdminQueryAuthOrderApiTests(unittest.TestCase):
    def setUp(self) -> None:
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        self.client = TestClient(app)

    def test_read_routes_authenticate_before_validating_query_params(self) -> None:
        paths = [
            "/api/admin/audit-logs?limit=not-an-int",
            "/api/admin/users?limit=not-an-int",
            "/api/admin/chat-async-jobs?limit=not-an-int",
            "/api/admin/graph-runs?limit=not-an-int",
            "/api/admin/graph-runs/graph-run-1/node-runs?limit=not-an-int",
            "/api/admin/graph-runs/graph-run-1/tool-runs?limit=not-an-int",
        ]

        for path in paths:
            response = self.client.get(path)

            self.assertIn(response.status_code, {401, 403}, path)
            self.assertNotEqual(response.status_code, 422, path)


if __name__ == "__main__":
    unittest.main()
