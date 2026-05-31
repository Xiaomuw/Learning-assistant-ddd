from __future__ import annotations

import inspect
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


EXPECTED_ADMIN_ROUTE_PERMISSIONS = {
    ("GET", "/admin/me"): "Depends(require_admin)",
    ("GET", "/admin/dashboard"): "Depends(require_admin_read)",
    ("GET", "/admin/audit-logs"): "Depends(require_admin_read)",
    ("GET", "/admin/users"): "Depends(require_admin_read)",
    ("GET", "/admin/users/{user_id}"): "Depends(require_admin_read)",
    ("POST", "/admin/users/{user_id}/status"): "Depends(require_user_write_admin)",
    ("POST", "/admin/users/{user_id}/refresh-tokens/revoke"): "Depends(require_user_write_admin)",
    ("POST", "/admin/users/{user_id}/mastery/re-evaluate"): "Depends(require_mastery_write_admin)",
    ("GET", "/admin/chat-async-jobs"): "Depends(require_admin_read)",
    ("GET", "/admin/chat-async-jobs/{job_id}"): "Depends(require_admin_read)",
    ("POST", "/admin/chat-async-jobs/{job_id}/retry"): "Depends(require_chat_job_write_admin)",
    ("GET", "/admin/graph-runs"): "Depends(require_admin_read)",
    ("GET", "/admin/graph-runs/{graph_run_id}"): "Depends(require_admin_read)",
    ("GET", "/admin/graph-runs/{graph_run_id}/node-runs"): "Depends(require_admin_read)",
    ("GET", "/admin/graph-runs/{graph_run_id}/tool-runs"): "Depends(require_admin_read)",
    ("POST", "/admin/system/model"): "Depends(require_model_config_write_admin)",
    ("GET", "/admin/system/model/health"): "Depends(require_admin_read)",
    ("GET", "/admin/system/langsmith/health"): "Depends(require_admin_read)",
    ("GET", "/admin/notebooks"): "Depends(require_admin_read)",
    ("POST", "/admin/notebooks"): "Depends(require_notebook_write_admin)",
    ("PUT", "/admin/notebooks/{subject_id}"): "Depends(require_notebook_write_admin)",
    ("DELETE", "/admin/notebooks/{subject_id}"): "Depends(require_notebook_write_admin)",
    ("GET", "/admin/notebooks/{subject_id}/knowledge/status"): "Depends(require_admin_read)",
    ("POST", "/admin/notebooks/{subject_id}/knowledge/generate"): "Depends(require_knowledge_base_write_admin)",
    ("POST", "/admin/notebooks/{subject_id}/knowledge/rebuild"): "Depends(require_knowledge_base_write_admin)",
    ("POST", "/admin/questions/import"): "Depends(require_question_write_admin)",
    ("POST", "/admin/questions/{question_id}/retire"): "Depends(require_question_write_admin)",
}


def _admin_route_map() -> dict[tuple[str, str], APIRoute]:
    routes: dict[tuple[str, str], APIRoute] = {}
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        for method in sorted((route.methods or set()) - {"HEAD", "OPTIONS"}):
            routes[(method, route.path)] = route
    return routes


class AdminRoutePermissionsContractTest(unittest.TestCase):
    def test_admin_routes_have_expected_permission_dependencies(self) -> None:
        routes = _admin_route_map()

        self.assertEqual(set(routes), set(EXPECTED_ADMIN_ROUTE_PERMISSIONS))
        for route_key, expected_dependency in EXPECTED_ADMIN_ROUTE_PERMISSIONS.items():
            source = inspect.getsource(routes[route_key].endpoint)
            self.assertIn(expected_dependency, source, f"{route_key} must use {expected_dependency}")

    def test_admin_write_routes_require_specific_write_permissions(self) -> None:
        for route_key, expected_dependency in EXPECTED_ADMIN_ROUTE_PERMISSIONS.items():
            method, path = route_key
            with self.subTest(route=route_key):
                if method in {"POST", "PUT", "DELETE"}:
                    self.assertIn("_write_admin", expected_dependency, f"{path} must use a write permission dependency")
                    self.assertNotIn("require_admin_read", expected_dependency)
                    self.assertNotEqual(expected_dependency, "Depends(require_admin)")
                else:
                    self.assertNotIn("_write_admin", expected_dependency, f"{path} is read-only and must not require write admin")


if __name__ == "__main__":
    unittest.main()
