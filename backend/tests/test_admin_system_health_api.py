from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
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


class AdminSystemHealthApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.admin = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="support_admin",
            permissions=["admin:read"],
        )
        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        app.dependency_overrides[admin_router.require_admin_read] = lambda: self.admin
        app.dependency_overrides[admin_router.require_model_config_write_admin] = lambda: self.admin
        self.client = TestClient(app)

    def test_model_health_redacts_known_api_key_from_error(self) -> None:
        with patch(
            "app.application.admin.service.get_model_health_snapshot",
            return_value=SimpleNamespace(
                chat_model="z-ai/glm4.7",
                chat_model_ok=False,
                chat_model_error="bad token secret-token-for-test",
                model_switching_enabled=True,
                model_switching_status="available",
                supports_tool_calling=True,
                supports_structured_output=True,
            ),
        ):
            response = self.client.get("/api/admin/system/model/health?chat_model=z-ai/glm4.7")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["chat_model"], "z-ai/glm4.7")
        self.assertFalse(payload["chat_model_ok"])
        self.assertEqual(payload["chat_model_error"], "[redacted]")
        self.assertNotIn("secret-token-for-test", str(payload))

    def test_model_health_ignores_requested_model_when_switching_disabled(self) -> None:
        with patch(
            "app.application.admin.service.get_model_health_snapshot",
            return_value=SimpleNamespace(
                chat_model="llama3.3-70b-instruct",
                chat_model_ok=True,
                chat_model_error=None,
                model_switching_enabled=False,
                model_switching_status="development api_key=secret-token",
                supports_tool_calling=True,
                supports_structured_output=True,
            ),
        ) as mocked_health:
            response = self.client.get("/api/admin/system/model/health?chat_model=z-ai/glm4.7")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["chat_model"], "llama3.3-70b-instruct")
        self.assertEqual(response.json()["model_switching_status"], "other")
        self.assertNotIn("secret-token", str(response.json()))
        mocked_health.assert_called_once_with("z-ai/glm4.7")

    def test_update_model_config_requires_model_config_write_and_delegates_to_admin_service(self) -> None:
        with patch(
            "app.interfaces.api.admin.router.update_admin_model_config",
            return_value=admin_router.AdminModelConfigUpdateResponse(
                current_model="z-ai/glm4.7",
                model_switching_enabled=True,
                model_switching_status="available",
                locked_model="llama3.3-70b-instruct",
                message="模型配置已更新",
            ),
        ) as mocked_update:
            response = self.client.post("/api/admin/system/model", json={"chat_model": "z-ai/glm4.7"})

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["current_model"], "z-ai/glm4.7")
        mocked_update.assert_called_once_with(actor=self.admin, chat_model="z-ai/glm4.7")

    def test_langsmith_health_returns_redacted_status_contract(self) -> None:
        with patch(
            "app.application.admin.service.get_langsmith_health_snapshot",
            return_value={
                "status": "client_ready",
                "enabled": True,
                "project": "Learning Assistant",
                "endpoint": "https://api.smith.langchain.com",
                "has_api_key": True,
                "sdk_available": True,
                "client_ready": True,
                "langchain_tracing_v2": True,
                "langchain_project": "Learning Assistant",
                "langchain_endpoint": "https://api.smith.langchain.com",
                "host": "api.smith.langchain.com",
            },
        ):
            response = self.client.get("/api/admin/system/langsmith/health")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertTrue(payload["has_api_key"])
        self.assertTrue(payload["client_ready"])
        self.assertNotIn("LANGSMITH_API_KEY", str(payload))
        self.assertNotIn("secret", str(payload).lower())

    def test_langsmith_health_sanitizes_status_labels(self) -> None:
        with patch(
            "app.application.admin.service.get_langsmith_health_snapshot",
            return_value={
                "status": "client_ready api_key=secret-token",
                "enabled": True,
                "project": "Learning Assistant api_key=secret-token",
                "endpoint": "https://user:secret-token@api.smith.langchain.com/path",
                "has_api_key": True,
                "sdk_available": True,
                "client_ready": False,
                "langchain_tracing_v2": True,
                "langchain_project": "secret-token project",
                "langchain_endpoint": "https://api.smith.langchain.com?token=secret-token",
                "host": "api_key-secret-token.example.com",
                "error_type": "TimeoutError api_key=secret-token",
                "unexpected_raw_error": "secret-token",
            },
        ):
            response = self.client.get("/api/admin/system/langsmith/health")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["status"], "other")
        self.assertEqual(payload["project"], "[redacted]")
        self.assertEqual(payload["endpoint"], "other")
        self.assertEqual(payload["langchain_project"], "[redacted]")
        self.assertEqual(payload["langchain_endpoint"], "other")
        self.assertEqual(payload["host"], "other")
        self.assertEqual(payload["error_type"], "other")
        self.assertNotIn("unexpected_raw_error", str(payload))
        self.assertNotIn("secret-token", str(payload))

    def test_model_health_hides_plain_provider_error_text(self) -> None:
        with patch(
            "app.application.admin.service.get_model_health_snapshot",
            return_value=SimpleNamespace(
                chat_model="z-ai/glm4.7",
                chat_model_ok=False,
                chat_model_error="quota exceeded",
                model_switching_enabled=True,
                model_switching_status="available",
                supports_tool_calling=True,
                supports_structured_output=True,
            ),
        ):
            response = self.client.get("/api/admin/system/model/health?chat_model=z-ai/glm4.7")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["chat_model_error"], "[redacted]")
        self.assertNotIn("quota exceeded", str(payload))


if __name__ == "__main__":
    unittest.main()
