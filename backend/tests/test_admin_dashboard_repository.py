from __future__ import annotations

import os
import sys
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch

from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.infrastructure.db.database import Base
from app.infrastructure.db.models import (
    ChatAsyncJobModel,
    GraphRunModel,
    NodeRunModel,
    SubjectModel,
    ToolRunModel,
    UserModel,
)
from app.infrastructure.db.repositories.admin_dashboard import get_admin_dashboard_snapshot


class AdminDashboardRepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine("sqlite+pysqlite:///:memory:", future=True)
        self.SessionLocal = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        self.tables = [
            UserModel.__table__,
            SubjectModel.__table__,
            ChatAsyncJobModel.__table__,
            GraphRunModel.__table__,
            NodeRunModel.__table__,
            ToolRunModel.__table__,
        ]
        Base.metadata.create_all(bind=self.engine, tables=self.tables)

        with self.session_scope() as session:
            session.add(UserModel(id="u-active", email="active@example.com", password_hash="secret", status="active"))
            session.add(UserModel(id="u-disabled", email="disabled@example.com", password_hash="secret", status="disabled"))
            session.add(SubjectModel(id="notebook-a", name="Notebook A", icon="A", description=""))
            session.add(ChatAsyncJobModel(job_id="job-pending", user_id="u-active", session_id="s1", request_id="r1", status="pending"))
            session.add(ChatAsyncJobModel(job_id="job-failed", user_id="u-active", session_id="s2", request_id="r2", status="failed"))
            session.add(
                ChatAsyncJobModel(
                    job_id="job-legacy-sensitive-status",
                    user_id="u-active",
                    session_id="s3",
                    request_id="r3",
                    status="failed api_key=secret-token",
                )
            )
            session.add(GraphRunModel(id="graph-completed", status="completed"))
            session.add(GraphRunModel(id="graph-sensitive-status", status="completed api_key=secret-token"))
            session.add(NodeRunModel(id="node-running", graph_run_id="graph-completed", node_name="qa", status="running"))
            session.add(NodeRunModel(id="node-sensitive-status", graph_run_id="graph-completed", node_name="qa", status="running api_key=secret-token"))
            session.add(
                ToolRunModel(
                    id="tool-success",
                    graph_run_id="graph-completed",
                    tool_id="web",
                    provider="tavily",
                    capability="web_search",
                    status="success",
                    input_summary="do not expose this input",
                )
            )
            session.add(
                ToolRunModel(
                    id="tool-sensitive-status",
                    graph_run_id="graph-completed",
                    tool_id="web",
                    provider="tavily",
                    capability="web_search",
                    status="success api_key=secret-token",
                )
            )

    def tearDown(self) -> None:
        Base.metadata.drop_all(bind=self.engine, tables=self.tables)
        self.engine.dispose()

    @contextmanager
    def session_scope(self):
        session = self.SessionLocal()
        try:
            yield session
            session.commit()
        except Exception:
            session.rollback()
            raise
        finally:
            session.close()

    def test_dashboard_snapshot_returns_counts_without_sensitive_fields(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_dashboard.session_scope", self.session_scope):
            snapshot = get_admin_dashboard_snapshot()

        payload = snapshot.model_dump()
        self.assertTrue(payload["generated_at"])
        self.assertEqual(payload["users"], {"total": 2, "by_status": {"active": 1, "disabled": 1}})
        self.assertEqual(payload["notebooks"], {"total": 1, "by_status": {}})
        self.assertEqual(payload["chat_async_jobs"], {"total": 3, "by_status": {"failed": 1, "other": 1, "pending": 1}})
        self.assertEqual(payload["graph_runs"], {"total": 2, "by_status": {"completed": 1, "other": 1}})
        self.assertEqual(payload["node_runs"], {"total": 2, "by_status": {"running": 1, "other": 1}})
        self.assertEqual(payload["tool_runs"], {"total": 2, "by_status": {"success": 1, "other": 1}})
        self.assertNotIn("password_hash", str(payload))
        self.assertNotIn("request_payload", str(payload))
        self.assertNotIn("do not expose this input", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(payload))


if __name__ == "__main__":
    unittest.main()
