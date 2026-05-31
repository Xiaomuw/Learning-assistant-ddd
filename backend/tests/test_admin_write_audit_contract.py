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

from app.application.admin import service as admin_service
from app.interfaces.api.admin import router as admin_router
from app.interfaces.api import model_config, subjects


EXPECTED_ADMIN_SERVICE_WRITE_ACTIONS = {
    "create_admin_notebook": "notebook.create",
    "delete_admin_notebook": "notebook.delete",
    "generate_admin_notebook_knowledge_base": "knowledge_base.generate",
    "update_admin_user_status": "user.update_status",
    "update_admin_model_config": "model_config.update_chat_model",
    "update_admin_notebook": "notebook.update",
    "revoke_admin_user_refresh_tokens": "user.revoke_refresh_tokens",
    "retry_admin_chat_async_job": "chat_async_job.retry",
    "rebuild_admin_notebook_knowledge_base": "knowledge_base.rebuild",
    "import_admin_practice_questions": "question.import",
    "retire_admin_practice_question": "question.retire",
    "re_evaluate_admin_mastery": "mastery.re_evaluate",
}

WRITE_SERVICE_PREFIXES = (
    "create_admin_",
    "delete_admin_",
    "generate_admin_",
    "update_admin_",
    "revoke_admin_",
    "retry_admin_",
    "rebuild_admin_",
    "import_admin_",
    "retire_admin_",
    "re_evaluate_admin_",
)

EXPECTED_AUDITED_INTERFACE_WRITES = [
    (model_config.router, "/settings/model", "PUT"),
    (subjects.router, "/subjects", "POST"),
    (subjects.router, "/subjects/{subject_id}", "PUT"),
    (subjects.router, "/subjects/{subject_id}", "DELETE"),
    (subjects.router, "/subjects/{subject_id}/generate", "POST"),
    (subjects.router, "/notebooks", "POST"),
    (subjects.router, "/notebooks/{subject_id}", "PUT"),
    (subjects.router, "/notebooks/{subject_id}", "DELETE"),
    (subjects.router, "/notebooks/{subject_id}/generate", "POST"),
]

EXPECTED_ADMIN_WRITE_ROUTE_SERVICE_CALLS = {
    ("POST", "/admin/users/{user_id}/status"): "update_admin_user_status",
    ("POST", "/admin/users/{user_id}/refresh-tokens/revoke"): "revoke_admin_user_refresh_tokens",
    ("POST", "/admin/users/{user_id}/mastery/re-evaluate"): "re_evaluate_admin_mastery",
    ("POST", "/admin/system/model"): "update_admin_model_config",
    ("POST", "/admin/notebooks"): "create_admin_notebook",
    ("PUT", "/admin/notebooks/{subject_id}"): "update_admin_notebook",
    ("DELETE", "/admin/notebooks/{subject_id}"): "delete_admin_notebook",
    ("POST", "/admin/notebooks/{subject_id}/knowledge/generate"): "generate_admin_notebook_knowledge_base",
    ("POST", "/admin/chat-async-jobs/{job_id}/retry"): "retry_admin_chat_async_job",
    ("POST", "/admin/notebooks/{subject_id}/knowledge/rebuild"): "rebuild_admin_notebook_knowledge_base",
    ("POST", "/admin/questions/import"): "import_admin_practice_questions",
    ("POST", "/admin/questions/{question_id}/retire"): "retire_admin_practice_question",
}


def _route_endpoint_source(router: object, path: str, method: str) -> str:
    routes = getattr(router, "routes", [])
    for route in routes:
        if isinstance(route, APIRoute) and route.path == path and method in route.methods:
            return inspect.getsource(route.endpoint)
    available = sorted(
        f"{','.join(sorted(route.methods or []))} {route.path}"
        for route in routes
        if isinstance(route, APIRoute)
    )
    raise AssertionError(f"Route {method} {path} not found. Available routes: {available}")


def _admin_write_route_map() -> dict[tuple[str, str], APIRoute]:
    routes: dict[tuple[str, str], APIRoute] = {}
    for route in admin_router.router.routes:
        if isinstance(route, APIRoute) and route.path.startswith("/admin/"):
            for method in sorted((route.methods or set()) & {"POST", "PUT", "DELETE"}):
                routes[(method, route.path)] = route
    return routes


def _source(relative_path: str) -> str:
    return (BACKEND_ROOT / relative_path).read_text(encoding="utf-8")


class AdminWriteAuditContractTest(unittest.TestCase):
    def test_all_admin_service_write_operations_record_audit_events(self) -> None:
        discovered_write_functions = {
            name
            for name, value in inspect.getmembers(admin_service, inspect.isfunction)
            if name.startswith(WRITE_SERVICE_PREFIXES)
            and getattr(value, "__module__", "") == admin_service.__name__
        }

        self.assertEqual(discovered_write_functions, set(EXPECTED_ADMIN_SERVICE_WRITE_ACTIONS))
        for function_name, expected_action in EXPECTED_ADMIN_SERVICE_WRITE_ACTIONS.items():
            function = getattr(admin_service, function_name)
            signature = inspect.signature(function)
            self.assertIn("actor", signature.parameters, function_name)
            self.assertIs(signature.parameters["actor"].default, inspect.Parameter.empty, function_name)

            source = inspect.getsource(function)
            self.assertIn("record_admin_audit_event(", source, function_name)
            self.assertIn(f'action="{expected_action}"', source, function_name)
            self.assertIn("actor=actor", source, function_name)
            self.assertIn("target_type=", source, function_name)
            self.assertIn("target_id=", source, function_name)
            self.assertIn("payload=", source, function_name)

    def test_public_high_risk_admin_gated_writes_record_audit_events(self) -> None:
        for router, path, method in EXPECTED_AUDITED_INTERFACE_WRITES:
            source = _route_endpoint_source(router, path, method)
            route_label = f"{method} {path}"
            self.assertIn("AdminPrincipal", source, route_label)
            self.assertIn("Depends(", source, route_label)
            if "record_admin_audit_event(" in source:
                self.assertIn("actor=", source, route_label)
                self.assertIn("target_type=", source, route_label)
                self.assertIn("target_id=", source, route_label)
                self.assertIn("payload=", source, route_label)
            else:
                delegated = [
                    name
                    for name in EXPECTED_ADMIN_SERVICE_WRITE_ACTIONS
                    if name in source
                ]
                self.assertTrue(delegated, f"{route_label} must either audit directly or delegate to audited admin service")
                self.assertIn("actor=admin", source, route_label)

    def test_public_high_risk_routes_delegate_admin_writes_instead_of_inlining_admin_logic(self) -> None:
        model_config_source = _source("app/interfaces/api/model_config.py")
        subjects_source = _source("app/interfaces/api/subjects.py")

        for source, label in (
            (model_config_source, "model_config API"),
            (subjects_source, "subjects API"),
        ):
            self.assertNotIn("record_admin_audit_event", source, label)

        self.assertIn("update_admin_model_config", model_config_source)
        self.assertNotIn("update_active_chat_model", model_config_source)

        for admin_service_call in (
            "create_admin_notebook",
            "update_admin_notebook",
            "delete_admin_notebook",
            "generate_admin_notebook_knowledge_base",
        ):
            self.assertIn(admin_service_call, subjects_source)
        for direct_notebook_write in (
            "create_notebook(",
            "update_notebook(",
            "delete_notebook(",
            "generate_notebook_knowledge_base(",
        ):
            self.assertNotIn(direct_notebook_write, subjects_source)

    def test_admin_write_routes_call_audited_admin_service_operations(self) -> None:
        routes = _admin_write_route_map()

        self.assertEqual(set(routes), set(EXPECTED_ADMIN_WRITE_ROUTE_SERVICE_CALLS))
        for route_key, expected_service_call in EXPECTED_ADMIN_WRITE_ROUTE_SERVICE_CALLS.items():
            source = inspect.getsource(routes[route_key].endpoint)
            self.assertIn(expected_service_call, source, f"{route_key} must call {expected_service_call}")
            self.assertIn(expected_service_call, EXPECTED_ADMIN_SERVICE_WRITE_ACTIONS)


if __name__ == "__main__":
    unittest.main()
