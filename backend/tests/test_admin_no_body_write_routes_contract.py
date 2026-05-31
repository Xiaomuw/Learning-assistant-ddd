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

from app.interfaces.api.admin import router as admin_router


EXPECTED_ADMIN_BODYLESS_WRITE_ROUTES = {
    ("POST", "/admin/users/{user_id}/refresh-tokens/revoke"),
    ("POST", "/admin/chat-async-jobs/{job_id}/retry"),
    ("DELETE", "/admin/notebooks/{subject_id}"),
    ("POST", "/admin/notebooks/{subject_id}/knowledge/generate"),
    ("POST", "/admin/questions/{question_id}/retire"),
}


def _admin_bodyless_write_routes() -> dict[tuple[str, str], APIRoute]:
    routes: dict[tuple[str, str], APIRoute] = {}
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        if route.body_field is not None:
            continue
        for method in sorted((route.methods or set()) & {"POST", "PUT", "PATCH", "DELETE"}):
            routes[(method, route.path)] = route
    return routes


class AdminNoBodyWriteRoutesContractTest(unittest.TestCase):
    def test_bodyless_admin_write_routes_reject_unexpected_request_bodies(self) -> None:
        routes = _admin_bodyless_write_routes()

        self.assertEqual(set(routes), EXPECTED_ADMIN_BODYLESS_WRITE_ROUTES)
        for route_key, route in routes.items():
            with self.subTest(route=route_key):
                calls = {dependency.call for dependency in route.dependant.dependencies}
                self.assertIn(admin_router.reject_unexpected_admin_request_body, calls)


if __name__ == "__main__":
    unittest.main()
