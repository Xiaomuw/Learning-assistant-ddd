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

from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary


class AdminRequestBodyStrictApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="super_admin",
            permissions=[
                "admin:read",
                "user:write",
                "knowledge_base:write",
                "chat_job:write",
                "question:write",
                "mastery:write",
                "notebook:write",
            ],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        for dependency in [
            admin_router.require_admin_read,
            admin_router.require_user_write_admin,
            admin_router.require_knowledge_base_write_admin,
            admin_router.require_chat_job_write_admin,
            admin_router.require_question_write_admin,
            admin_router.require_mastery_write_admin,
            admin_router.require_notebook_write_admin,
            admin_router.require_model_config_write_admin,
        ]:
            app.dependency_overrides[dependency] = lambda: self.admin
        self.client = TestClient(app)

    def test_admin_bodyful_write_routes_reject_unknown_top_level_fields_before_service(self) -> None:
        cases = [
            (
                "/api/admin/users/user-1/status",
                {"status": "disabled", "operator_note": "raw note must not enter service"},
                "app.interfaces.api.admin.router.update_admin_user_status",
            ),
            (
                "/api/admin/notebooks",
                {"name": "Notebook", "icon": "N", "description": "", "operator_note": "raw note must not enter service"},
                "app.interfaces.api.admin.router.create_admin_notebook",
            ),
            (
                "/api/admin/notebooks/data-structure/knowledge/rebuild",
                {"source": "builtin_seed", "operator_note": "raw note must not enter service"},
                "app.interfaces.api.admin.router.rebuild_admin_notebook_knowledge_base",
            ),
            (
                "/api/admin/questions/import",
                {
                    "items": [{"question_id": "q1", "stem": "input-only item"}],
                    "on_conflict": "skip",
                    "source_file": "admin-inline.json",
                    "operator_note": "raw note must not enter service",
                },
                "app.interfaces.api.admin.router.import_admin_practice_questions",
            ),
            (
                "/api/admin/users/user-1/mastery/re-evaluate",
                {"subject_id": "network", "operator_note": "raw note must not enter service"},
                "app.interfaces.api.admin.router.re_evaluate_admin_mastery",
            ),
        ]

        for path, body, service_path in cases:
            with self.subTest(path=path), patch(service_path) as mocked_service:
                response = self.client.post(path, json=body)

                self.assertEqual(response.status_code, 422)
                self.assertIn("extra_forbidden", str(response.json()))
                self.assertIn("[redacted]", str(response.json()))
                self.assertNotIn("raw note", str(response.json()))
                self.assertNotIn("input-only item", str(response.json()))
                mocked_service.assert_not_called()

    def test_admin_bodyful_write_routes_redact_invalid_field_values_before_service(self) -> None:
        cases = [
            (
                "/api/admin/users/user-1/status",
                {"status": "disabled api_key=secret-token"},
                "app.interfaces.api.admin.router.update_admin_user_status",
            ),
            (
                "/api/admin/system/model",
                {"chat_model": ""},
                "app.interfaces.api.admin.router.update_admin_model_config",
            ),
            (
                "/api/admin/users/user-1/mastery/re-evaluate",
                {"subject_id": "x" * 501},
                "app.interfaces.api.admin.router.re_evaluate_admin_mastery",
            ),
        ]

        for path, body, service_path in cases:
            with self.subTest(path=path), patch(service_path) as mocked_service:
                response = self.client.post(path, json=body)

                self.assertEqual(response.status_code, 422)
                self.assertIn("[redacted]", str(response.json()))
                self.assertNotIn("secret-token", str(response.json()))
                self.assertNotIn("api_key", str(response.json()))
                self.assertNotIn("x" * 100, str(response.json()))
                mocked_service.assert_not_called()

    def test_admin_read_routes_redact_invalid_query_values_before_service(self) -> None:
        cases = [
            (
                "/api/admin/users?limit=api_key=secret-token",
                "app.interfaces.api.admin.router.list_admin_users",
            ),
            (
                "/api/admin/chat-async-jobs?offset=api_key=secret-token",
                "app.interfaces.api.admin.router.list_admin_chat_async_jobs",
            ),
        ]

        for path, service_path in cases:
            with self.subTest(path=path), patch(service_path) as mocked_service:
                response = self.client.get(path)

                self.assertEqual(response.status_code, 422)
                self.assertIn("[redacted]", str(response.json()))
                self.assertNotIn("secret-token", str(response.json()))
                self.assertNotIn("api_key", str(response.json()))
                mocked_service.assert_not_called()

    def test_admin_validation_error_messages_are_redacted_when_sensitive(self) -> None:
        errors = [
            {
                "type": "value_error",
                "loc": ["query", "limit"],
                "msg": "custom validator leaked api_key=secret-token",
                "input": "api_key=secret-token",
            }
        ]

        redacted = admin_router._redacted_admin_validation_errors(errors)

        self.assertEqual(redacted[0]["msg"], "Invalid admin request")
        self.assertEqual(redacted[0]["input"], "[redacted]")
        self.assertNotIn("secret-token", str(redacted))
        self.assertNotIn("api_key", str(redacted))

    def test_admin_validation_errors_drop_context_and_url_metadata(self) -> None:
        errors = [
            {
                "type": "value_error",
                "loc": ["body", "status"],
                "msg": "Value error",
                "input": "api_key=secret-token",
                "ctx": {"error": "secret-token"},
                "url": "https://errors.example.com/api_key-secret-token",
            }
        ]

        redacted = admin_router._redacted_admin_validation_errors(errors)

        self.assertEqual(set(redacted[0]), {"type", "loc", "msg", "input"})
        self.assertEqual(redacted[0]["input"], "[redacted]")
        self.assertNotIn("ctx", str(redacted))
        self.assertNotIn("url", str(redacted))
        self.assertNotIn("secret-token", str(redacted))
        self.assertNotIn("api_key", str(redacted))

    def test_admin_validation_error_helper_has_safe_field_whitelist_contract(self) -> None:
        source = (BACKEND_ROOT / "app/interfaces/api/admin/router.py").read_text(encoding="utf-8")

        self.assertIn('"type": error.get("type", "validation_error")', source)
        self.assertIn('"loc": error.get("loc", [])', source)
        self.assertIn('"msg": safe_admin_text(', source)
        self.assertIn('item["input"] = "[redacted]"', source)
        self.assertNotIn('error.get("ctx"', source)
        self.assertNotIn('error.get("url"', source)
        self.assertNotIn('item["input"] = error', source)

    def test_admin_router_keeps_private_redacting_route_contract(self) -> None:
        source = (BACKEND_ROOT / "app/interfaces/api/admin/router.py").read_text(encoding="utf-8")

        self.assertIn("route_class=AdminRoute", source)
        self.assertIn("include_in_schema=False", source)
        self.assertIn("except RequestValidationError as exc:", source)
        self.assertIn("_redacted_admin_validation_errors(exc.errors())", source)

    def test_admin_no_body_rejection_helper_has_redacted_body_contract(self) -> None:
        source = (BACKEND_ROOT / "app/interfaces/api/admin/router.py").read_text(encoding="utf-8")

        self.assertIn("body = await request.body()", source)
        self.assertIn('"type": "extra_forbidden"', source)
        self.assertIn('"loc": ["body"]', source)
        self.assertIn('"input": "[redacted]"', source)
        self.assertNotIn("await request.json()", source)
        self.assertNotIn('"input": body', source)

    def test_admin_no_body_write_routes_reject_any_request_body_before_service(self) -> None:
        cases = [
            (
                "POST",
                "/api/admin/users/user-1/refresh-tokens/revoke",
                "app.interfaces.api.admin.router.revoke_admin_user_refresh_tokens",
            ),
            (
                "POST",
                "/api/admin/chat-async-jobs/job-1/retry",
                "app.interfaces.api.admin.router.retry_admin_chat_async_job",
            ),
            (
                "DELETE",
                "/api/admin/notebooks/custom-notebook",
                "app.interfaces.api.admin.router.delete_admin_notebook",
            ),
            (
                "POST",
                "/api/admin/notebooks/data-structure/knowledge/generate",
                "app.interfaces.api.admin.router.generate_admin_notebook_knowledge_base",
            ),
            (
                "POST",
                "/api/admin/questions/q1/retire",
                "app.interfaces.api.admin.router.retire_admin_practice_question",
            ),
        ]

        for method, path, service_path in cases:
            with self.subTest(path=path), patch(service_path) as mocked_service:
                response = self.client.request(
                    method,
                    path,
                    json={"operator_note": "raw note must not be silently ignored"},
                )

                self.assertEqual(response.status_code, 422)
                self.assertIn("Request body is not allowed", str(response.json()))
                self.assertEqual(response.json()["detail"][0]["input"], "[redacted]")
                self.assertEqual(set(response.json()["detail"][0]), {"type", "loc", "msg", "input"})
                self.assertNotIn("raw note", str(response.json()))
                mocked_service.assert_not_called()

    def test_admin_no_body_write_routes_redact_opaque_request_body_before_service(self) -> None:
        with patch("app.interfaces.api.admin.router.revoke_admin_user_refresh_tokens") as mocked_service:
            response = self.client.post(
                "/api/admin/users/user-1/refresh-tokens/revoke",
                content=b"api_key=secret-token",
                headers={"content-type": "text/plain"},
            )

        self.assertEqual(response.status_code, 422)
        self.assertEqual(response.json()["detail"][0]["input"], "[redacted]")
        self.assertEqual(set(response.json()["detail"][0]), {"type", "loc", "msg", "input"})
        self.assertNotIn("secret-token", str(response.json()))
        self.assertNotIn("api_key", str(response.json()))
        mocked_service.assert_not_called()


if __name__ == "__main__":
    unittest.main()
