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


class AdminDashboardApiTest(unittest.TestCase):
    def setUp(self) -> None:
        self.db_schema = TemporaryPostgresSchema()
        self.db_schema.__enter__()
        self.db_schema.configure_env()
        os.environ["JWT_SECRET_KEY"] = "test-secret-key-with-32-byte-length"

        for module_name in [
            "app.application.admin.service",
            "app.infrastructure.db.repositories.admin_dashboard",
            "app.infrastructure.db.repositories.admin_roles",
            "app.infrastructure.db.models",
            "app.infrastructure.db.database",
            "app.interfaces.api.admin.dependencies",
            "app.interfaces.api.admin.router",
            "app.interfaces.auth.dependencies",
        ]:
            sys.modules.pop(module_name, None)

        database = importlib.import_module("app.infrastructure.db.database")
        database.ensure_postgres_extensions()
        models = importlib.import_module("app.infrastructure.db.models")
        database.Base.metadata.create_all(bind=database.engine)

        self.admin_roles = importlib.import_module("app.infrastructure.db.repositories.admin_roles")
        self.auth_dependencies = importlib.import_module("app.interfaces.auth.dependencies")
        self.contracts = importlib.import_module("app.shared.schemas.contracts")
        admin_router = importlib.import_module("app.interfaces.api.admin.router")

        self.current_user = self.contracts.AuthUserView(
            id="normal-user",
            email="normal@example.com",
            display_name="普通用户",
            status="active",
        )

        with database.session_scope() as session:
            session.add(models.UserModel(id="user-active", email="active@example.com", password_hash="x", status="active"))
            session.add(models.UserModel(id="user-disabled", email="disabled@example.com", password_hash="x", status="disabled"))
            session.add(models.SubjectModel(id="notebook-a", name="Notebook A", icon="A", description=""))
            session.add(models.SubjectModel(id="notebook-b", name="Notebook B", icon="B", description=""))
            session.add(models.ChatAsyncJobModel(job_id="job-pending", user_id="user-active", session_id="s1", request_id="r1", status="pending"))
            session.add(models.ChatAsyncJobModel(job_id="job-completed", user_id="user-active", session_id="s2", request_id="r2", status="completed"))
            session.add(models.GraphRunModel(id="graph-completed", status="completed"))
            session.add(models.GraphRunModel(id="graph-failed", status="failed"))
            session.add(models.NodeRunModel(id="node-failed", graph_run_id="graph-failed", node_name="qa", status="failed"))
            session.add(
                models.ToolRunModel(
                    id="tool-success",
                    graph_run_id="graph-completed",
                    tool_id="web",
                    provider="tavily",
                    capability="web_search",
                    status="success",
                )
            )

        app = FastAPI()
        app.include_router(admin_router.router, prefix="/api")
        app.dependency_overrides[self.auth_dependencies.require_current_user] = lambda: self.current_user
        self.client = TestClient(app)

    def tearDown(self) -> None:
        self.db_schema.__exit__(None, None, None)

    def test_admin_dashboard_rejects_authenticated_non_admin(self) -> None:
        response = self.client.get("/api/admin/dashboard")

        self.assertEqual(response.status_code, 403)
        self.assertEqual(response.json()["detail"], "需要管理员权限")

    def test_admin_dashboard_returns_read_only_status_counts(self) -> None:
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

        response = self.client.get("/api/admin/dashboard")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertTrue(payload["generated_at"])
        self.assertEqual(payload["users"]["total"], 2)
        self.assertEqual(payload["users"]["by_status"], {"active": 1, "disabled": 1})
        self.assertEqual(payload["notebooks"]["total"], 2)
        self.assertEqual(payload["chat_async_jobs"]["by_status"], {"completed": 1, "pending": 1})
        self.assertEqual(payload["graph_runs"]["by_status"], {"completed": 1, "failed": 1})
        self.assertEqual(payload["node_runs"]["by_status"], {"failed": 1})
        self.assertEqual(payload["tool_runs"]["by_status"], {"success": 1})
        self.assertNotIn("password_hash", str(payload))
        self.assertNotIn("request_payload", str(payload))
        self.assertNotIn("input_summary", str(payload))


if __name__ == "__main__":
    unittest.main()
