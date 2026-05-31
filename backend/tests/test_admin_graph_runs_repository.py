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
from app.infrastructure.db.models import GraphRunModel, NodeRunModel, ToolRunModel
from app.infrastructure.db.repositories.admin_graph_runs import (
    get_admin_graph_run_record,
    list_admin_graph_run_records,
    list_admin_node_run_records,
    list_admin_tool_run_records,
)


class AdminGraphRunsRepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine("sqlite+pysqlite:///:memory:", future=True)
        self.SessionLocal = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        self.tables = [
            GraphRunModel.__table__,
            NodeRunModel.__table__,
            ToolRunModel.__table__,
        ]
        Base.metadata.create_all(bind=self.engine, tables=self.tables)

        with self.session_scope() as session:
            session.add(
                GraphRunModel(
                    id="graph-1",
                    graph_type="qa",
                    run_name="qagraph",
                    status="completed",
                    user_id="u1",
                    session_id="s1",
                    subject_id="data-structure",
                    langsmith_run_id="ls-run-1",
                    metadata_json={"tenant": "main", "api_key": "secret-token"},
                    inputs_summary={"question": "敏感问题", "has_user_message": True},
                    outputs_summary={"answer": "敏感答案", "route": "qagraph"},
                    latency_ms=42,
                )
            )
            session.add(
                GraphRunModel(
                    id="graph-2",
                    graph_type="mastery",
                    run_name="mastery",
                    status="failed api_key=secret-token",
                    user_id="u2",
                    session_id="s2",
                    subject_id="computer-network",
                    source_policy="notebook_only api_key=secret-token",
                    request_mode="review api_key=secret-token",
                    metadata_json=["api_key", "secret-token"],
                    inputs_summary="敏感输入摘要",
                    outputs_summary=42,
                    error_type="ProviderError api_key=secret-token",
                )
            )
            session.add(
                GraphRunModel(
                    id="graph api_key=secret-token",
                    graph_type="qa",
                    graph_version="v1 api_key=secret-token",
                    run_name="qagraph",
                    status="completed",
                    user_id="user api_key=secret-token",
                    session_id="session api_key=secret-token",
                    thread_id="thread api_key=secret-token",
                    subject_id="subject api_key=secret-token",
                    notebook_id="notebook api_key=secret-token",
                )
            )
            session.add(
                NodeRunModel(
                    id="node-1",
                    graph_run_id="graph-1",
                    node_name="qa_runtime",
                    status="completed",
                    input_summary={"question": "敏感问题"},
                    output_summary={"answer": "敏感答案"},
                    latency_ms=12,
                )
            )
            session.add(
                NodeRunModel(
                    id="node api_key=secret-token",
                    graph_run_id="graph-1",
                    node_name="qa_runtime",
                    status="completed",
                )
            )
            session.add(
                ToolRunModel(
                    id="tool-1",
                    graph_run_id="graph-1",
                    tool_id="web_search",
                    provider="tavily",
                    capability="web_search",
                    status="success",
                    input_summary="敏感工具输入",
                    output_summary={"document": "敏感网页正文"},
                    evidence_refs=[{"id": "e1", "source_type": "web"}],
                    latency_ms=30,
                )
            )
            session.add(
                ToolRunModel(
                    id="tool-2",
                    graph_run_id="graph-2",
                    tool_id="web_extract",
                    provider="mcp api_key=secret-token",
                    capability="web_extract api_key=secret-token",
                    status="failed api_key=secret-token",
                    input_summary="敏感工具输入",
                    output_summary={"tool_output": "敏感工具输出"},
                    evidence_refs={"api_key": "secret-token"},
                    latency_ms=18,
                    error_type="ToolError api_key=secret-token",
                )
            )
            session.add(
                ToolRunModel(
                    id="tool api_key=secret-token",
                    graph_run_id="graph-1",
                    tool_id="web_search",
                    provider="tavily",
                    capability="web_search",
                    status="success",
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

    def test_list_graph_runs_returns_metadata_without_summaries(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_graph_runs.session_scope", self.session_scope):
            result = list_admin_graph_run_records(user_id="u1", limit=10, offset=0)

        payload = result.model_dump()
        self.assertEqual(payload["total"], 1)
        self.assertEqual(payload["graph_runs"][0]["id"], "graph-1")
        self.assertTrue(payload["graph_runs"][0]["has_langsmith_run"])
        self.assertEqual(payload["graph_runs"][0]["node_run_count"], 2)
        self.assertEqual(payload["graph_runs"][0]["tool_run_count"], 2)
        self.assertNotIn("ls-run-1", str(payload))
        self.assertNotIn("敏感", str(payload))
        self.assertNotIn("secret-token", str(payload))

    def test_list_graph_runs_sanitizes_sensitive_trace_identifiers(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_graph_runs.session_scope", self.session_scope):
            result = list_admin_graph_run_records(user_id="user api_key=secret-token", limit=10, offset=0)

        payload = result.model_dump()
        self.assertEqual(payload["total"], 1)
        graph_run = payload["graph_runs"][0]
        self.assertEqual(graph_run["id"], "other")
        self.assertEqual(graph_run["graph_version"], "other")
        self.assertEqual(graph_run["user_id"], "other")
        self.assertEqual(graph_run["session_id"], "other")
        self.assertEqual(graph_run["thread_id"], "other")
        self.assertEqual(graph_run["subject_id"], "other")
        self.assertEqual(graph_run["notebook_id"], "other")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))

    def test_graph_detail_returns_only_safe_summary_keys(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_graph_runs.session_scope", self.session_scope):
            detail = get_admin_graph_run_record("graph-1")

        payload = detail.model_dump()
        self.assertEqual(payload["metadata_keys"], ["[redacted_key]", "tenant"])
        self.assertEqual(payload["inputs_summary_keys"], ["[redacted_key]"])
        self.assertEqual(payload["outputs_summary_keys"], ["[redacted_key]", "route"])
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("question", str(payload))
        self.assertNotIn("answer", str(payload))
        self.assertNotIn("敏感", str(payload))
        self.assertNotIn("secret-token", str(payload))

    def test_graph_detail_treats_non_object_summaries_as_empty_key_lists(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_graph_runs.session_scope", self.session_scope):
            detail = get_admin_graph_run_record("graph-2")

        payload = detail.model_dump()
        self.assertEqual(payload["metadata_keys"], [])
        self.assertEqual(payload["inputs_summary_keys"], [])
        self.assertEqual(payload["outputs_summary_keys"], [])
        self.assertEqual(payload["graph_run"]["status"], "other")
        self.assertEqual(payload["graph_run"]["source_policy"], "other")
        self.assertEqual(payload["graph_run"]["request_mode"], "other")
        self.assertEqual(payload["graph_run"]["error_type"], "other")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("敏感输入摘要", str(payload))

    def test_node_and_tool_lists_omit_input_and_output_summaries(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_graph_runs.session_scope", self.session_scope):
            node_runs = list_admin_node_run_records(graph_run_id="graph-1")
            tool_runs = list_admin_tool_run_records(graph_run_id="graph-1")

        node_payload = node_runs.model_dump()
        tool_payload = tool_runs.model_dump()
        self.assertTrue(any(item["node_name"] == "qa_runtime" for item in node_payload["node_runs"]))
        self.assertTrue(any(item["has_input_summary"] for item in node_payload["node_runs"]))
        self.assertTrue(any(item["has_output_summary"] for item in tool_payload["tool_runs"]))
        self.assertTrue(any(item["evidence_ref_count"] == 1 for item in tool_payload["tool_runs"]))
        self.assertTrue(any(item["id"] == "other" for item in node_payload["node_runs"]))
        self.assertTrue(any(item["id"] == "other" for item in tool_payload["tool_runs"]))
        self.assertNotIn("敏感", str(node_payload))
        self.assertNotIn("敏感", str(tool_payload))
        self.assertNotIn("secret-token", str(node_payload))
        self.assertNotIn("secret-token", str(tool_payload))
        self.assertNotIn("api_key", str(node_payload))
        self.assertNotIn("api_key", str(tool_payload))

    def test_tool_list_treats_non_list_evidence_refs_as_zero(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_graph_runs.session_scope", self.session_scope):
            tool_runs = list_admin_tool_run_records(graph_run_id="graph-2")

        payload = tool_runs.model_dump()
        self.assertEqual(payload["tool_runs"][0]["evidence_ref_count"], 0)
        self.assertEqual(payload["tool_runs"][0]["provider"], "other")
        self.assertEqual(payload["tool_runs"][0]["capability"], "other")
        self.assertEqual(payload["tool_runs"][0]["status"], "other")
        self.assertEqual(payload["tool_runs"][0]["error_type"], "other")
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("敏感", str(payload))


if __name__ == "__main__":
    unittest.main()
