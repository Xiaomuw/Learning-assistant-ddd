from __future__ import annotations

import unittest
from contextlib import ExitStack
import os
from pathlib import Path
import sys
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://learning_user:learning_password@localhost:5432/learning_assistant",
)

import app.interfaces.api.admin.router as admin_router_module
from app.interfaces.api.admin.router import router as admin_router


class _ExplodingService:
    def __init__(self, name: str) -> None:
        self.name = name

    def __getattr__(self, attr: str) -> object:
        raise AssertionError(
            f"{self.name}.{attr} should not be reached before admin auth"
        )


class AdminNoBodyAuthOrderApiTests(unittest.TestCase):
    def setUp(self) -> None:
        app = FastAPI()
        app.include_router(admin_router, prefix="/api")
        self.client = TestClient(app)

    def test_write_routes_authenticate_before_validating_or_rejecting_body(
        self,
    ) -> None:
        requests = [
            ("POST", "/api/admin/users/user-1/status"),
            ("POST", "/api/admin/users/user-1/refresh-tokens/revoke"),
            ("POST", "/api/admin/chat-async-jobs/job-1/retry"),
            ("DELETE", "/api/admin/notebooks/custom-notebook"),
            ("POST", "/api/admin/notebooks/data-structure/knowledge/generate"),
            ("POST", "/api/admin/notebooks/data-structure/knowledge/rebuild"),
            ("POST", "/api/admin/questions/import"),
            ("POST", "/api/admin/questions/q1/retire"),
            ("POST", "/api/admin/users/user-1/mastery/re-evaluate"),
        ]

        with ExitStack() as stack:
            for name in vars(admin_router_module):
                if name.endswith("_service"):
                    stack.enter_context(
                        patch.object(
                            admin_router_module,
                            name,
                            _ExplodingService(name),
                        )
                    )

            for method, path in requests:
                response = self.client.request(method, path, json={"unexpected": True})

                self.assertIn(response.status_code, {401, 403}, path)
                self.assertNotEqual(response.status_code, 422, path)


if __name__ == "__main__":
    unittest.main()
