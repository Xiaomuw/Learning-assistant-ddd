from __future__ import annotations

import importlib
import os
import sys
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from tests.postgres_test_utils import TemporaryPostgresSchema


class AdminApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.db_schema = TemporaryPostgresSchema()
        self.db_schema.__enter__()
        self.db_schema.configure_env()
        os.environ["JWT_SECRET_KEY"] = "test-secret-key-with-32-byte-length"

        for module_name in [
            "app.application.admin.service",
            "app.infrastructure.db.repositories.admin_audit_logs",
            "app.infrastructure.db.repositories.admin_roles",
            "app.infrastructure.db.repositories.bootstrap",
            "app.infrastructure.db.models",
            "app.infrastructure.db.database",
            "app.interfaces.api.admin.dependencies",
            "app.interfaces.api.admin.router",
            "app.interfaces.auth.dependencies",
        ]:
            sys.modules.pop(module_name, None)

        importlib.import_module("app.infrastructure.db.database").ensure_postgres_extensions()
        importlib.import_module("app.infrastructure.db.models")
        self.bootstrap_repos = importlib.import_module("app.infrastructure.db.repositories.bootstrap")
        self.bootstrap_repos.init_database()
        self.admin_roles = importlib.import_module("app.infrastructure.db.repositories.admin_roles")
        self.admin_service = importlib.import_module("app.application.admin.service")
        self.admin_audit_logs = importlib.import_module("app.infrastructure.db.repositories.admin_audit_logs")
        self.auth_dependencies = importlib.import_module("app.interfaces.auth.dependencies")
        self.contracts = importlib.import_module("app.shared.schemas.contracts")
        self.admin_schemas = importlib.import_module("app.shared.schemas.admin")
        admin_router = importlib.import_module("app.interfaces.api.admin.router")

        self.current_user = self.contracts.AuthUserView(
            id="normal-user",
            email="normal@example.com",
            display_name="普通用户",
            status="active",
        )

        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        app.dependency_overrides[self.auth_dependencies.require_current_user] = lambda: self.current_user
        self.client = TestClient(app)

    def tearDown(self) -> None:
        self.db_schema.__exit__(None, None, None)

    def test_admin_me_rejects_authenticated_non_admin(self) -> None:
        response = self.client.get("/api/admin/me")

        self.assertEqual(response.status_code, 403)
        self.assertEqual(response.json()["detail"], "需要管理员权限")

    def test_admin_me_returns_admin_role_and_permissions(self) -> None:
        self.current_user = self.contracts.AuthUserView(
            id="admin-user",
            email="admin@example.com",
            display_name="管理员",
            status="active",
        )
        self.admin_roles.upsert_admin_role_record(
            user_id="admin-user",
            role="super_admin",
            permissions=[],
            granted_by="seed",
        )

        response = self.client.get("/api/admin/me")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["user"]["id"], "admin-user")
        self.assertEqual(payload["role"], "super_admin")
        self.assertIn("admin:read", payload["permissions"])
        self.assertIn("model_config:write", payload["permissions"])

    def test_admin_me_sanitizes_current_admin_user_summary(self) -> None:
        self.current_user = self.contracts.AuthUserView(
            id="admin-user api_key=secret-token",
            email="api_key-secret-token@example.com",
            display_name="secret-token 管理员",
            status="active",
        )
        self.admin_roles.upsert_admin_role_record(
            user_id="admin-user api_key=secret-token",
            role="super_admin",
            permissions=[],
            granted_by="seed",
        )

        response = self.client.get("/api/admin/me")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["user"]["id"], "other")
        self.assertEqual(payload["user"]["email"], "[redacted]")
        self.assertEqual(payload["user"]["display_name"], "[redacted]")
        self.assertEqual(payload["user"]["status"], "active")
        self.assertEqual(payload["role"], "super_admin")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))

    def test_admin_audit_event_redacts_sensitive_payload(self) -> None:
        self.admin_roles.upsert_admin_role_record(
            user_id="admin-user",
            role="super_admin",
            permissions=[],
            granted_by="seed",
        )
        user = self.contracts.AuthUserView(
            id="admin-user",
            email="admin@example.com",
            display_name="管理员",
            status="active",
        )
        principal = self.admin_service.get_admin_principal(user)

        record = self.admin_service.record_admin_audit_event(
            actor=principal,
            action="test.secret_redaction",
            target_type="model_config",
            target_id="chat_model",
            payload={
                "chat_model": "safe-model",
                "api_key": "secret-value",
                "nested": {"refresh_token": "token-value"},
            },
        )

        self.assertEqual(record.actor_user_id, "admin-user")
        self.assertEqual(record.payload["chat_model"], "safe-model")
        self.assertEqual(record.payload["api_key"], "[redacted]")
        self.assertEqual(record.payload["nested"]["refresh_token"], "[redacted]")
        logs = self.admin_audit_logs.list_admin_audit_log_records(actor_user_id="admin-user")
        self.assertEqual(len(logs), 1)
        self.assertEqual(logs[0].action, "test.secret_redaction")


if __name__ == "__main__":
    unittest.main()
