from __future__ import annotations

import os
import sys
import unittest
from contextlib import ExitStack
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
os.environ.setdefault("JWT_SECRET_KEY", "test-secret-key-with-32-byte-length")

from app.interfaces.api import model_config, subjects


def _explode(*_args: object, **_kwargs: object) -> object:
    raise AssertionError("business service should not be reached before admin auth")


class PublicAdminGatedAuthOrderApiTests(unittest.TestCase):
    def setUp(self) -> None:
        app = FastAPI()
        app.include_router(model_config.router, prefix="/api")
        app.include_router(subjects.router, prefix="/api")
        self.client = TestClient(app)

    def test_high_risk_public_write_routes_authenticate_before_body_validation(
        self,
    ) -> None:
        routes = [
            ("PUT", "/api/settings/model"),
            ("POST", "/api/subjects"),
            ("POST", "/api/notebooks"),
            ("PUT", "/api/subjects/data-structure"),
            ("PUT", "/api/notebooks/data-structure"),
            ("DELETE", "/api/subjects/data-structure"),
            ("DELETE", "/api/notebooks/data-structure"),
            ("POST", "/api/subjects/data-structure/generate"),
            ("POST", "/api/notebooks/data-structure/generate"),
        ]

        with ExitStack() as stack:
            stack.enter_context(patch.object(model_config, "update_admin_model_config", _explode))
            for name in [
                "create_admin_notebook",
                "update_admin_notebook",
                "delete_admin_notebook",
                "generate_admin_notebook_knowledge_base",
            ]:
                stack.enter_context(patch.object(subjects, name, _explode))

            for method, path in routes:
                response = self.client.request(method, path, json={"unexpected": True})

                self.assertIn(response.status_code, {401, 403}, path)
                self.assertNotEqual(response.status_code, 422, path)


if __name__ == "__main__":
    unittest.main()
