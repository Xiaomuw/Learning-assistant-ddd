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

from app.application.errors import NotFoundError
from app.interfaces.api.admin import router as admin_router
from app.shared.schemas.admin import (
    AdminGraphRunDetailResponse,
    AdminGraphRunListItem,
    AdminGraphRunListResponse,
    AdminNodeRunListItem,
    AdminNodeRunListResponse,
    AdminPrincipal,
    AdminToolRunListItem,
    AdminToolRunListResponse,
    AdminUserSummary,
)


class AdminGraphRunsApiTest(unittest.TestCase):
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
        self.client = TestClient(app)

    def test_list_graph_runs_contract(self) -> None:
        response_payload = AdminGraphRunListResponse(
            total=1,
            limit=20,
            offset=0,
            graph_runs=[
                AdminGraphRunListItem(
                    id="graph-1",
                    graph_type="qa",
                    status="completed",
                    user_id="u1",
                )
            ],
        )

        with patch("app.interfaces.api.admin.router.list_admin_graph_runs", return_value=response_payload) as mocked_list:
            response = self.client.get("/api/admin/graph-runs?limit=20&status=completed&user_id=u1&graph_type=qa")

        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json()["graph_runs"][0]["id"], "graph-1")
        mocked_list.assert_called_once_with(
            limit=20,
            offset=0,
            status="completed",
            user_id="u1",
            graph_type="qa",
            session_id=None,
            subject_id=None,
        )

    def test_get_graph_run_detail_maps_not_found(self) -> None:
        with patch(
            "app.interfaces.api.admin.router.get_admin_graph_run_detail",
            side_effect=NotFoundError("graph_run 'missing' 不存在"),
        ):
            response = self.client.get("/api/admin/graph-runs/missing")

        self.assertEqual(response.status_code, 404)
        self.assertIn("missing", response.json()["detail"])

    def test_get_graph_run_detail_contract_omits_summary_values(self) -> None:
        detail = AdminGraphRunDetailResponse(
            graph_run=AdminGraphRunListItem(
                id="graph-1",
                graph_type="qa",
                status="completed",
                has_inputs_summary=True,
                has_outputs_summary=True,
            ),
            inputs_summary_keys=["question"],
            outputs_summary_keys=["answer"],
        )

        with patch("app.interfaces.api.admin.router.get_admin_graph_run_detail", return_value=detail):
            response = self.client.get("/api/admin/graph-runs/graph-1")

        self.assertEqual(response.status_code, 200)
        payload = response.json()
        self.assertEqual(payload["inputs_summary_keys"], ["question"])
        self.assertNotIn("敏感问题", str(payload))
        self.assertNotIn("敏感答案", str(payload))

    def test_node_and_tool_run_routes_contract(self) -> None:
        node_response = AdminNodeRunListResponse(
            total=1,
            node_runs=[AdminNodeRunListItem(id="node-1", graph_run_id="graph-1", node_name="qa")],
        )
        tool_response = AdminToolRunListResponse(
            total=1,
            tool_runs=[AdminToolRunListItem(id="tool-1", graph_run_id="graph-1", capability="web_search")],
        )

        with (
            patch("app.interfaces.api.admin.router.list_admin_node_runs", return_value=node_response) as mocked_nodes,
            patch("app.interfaces.api.admin.router.list_admin_tool_runs", return_value=tool_response) as mocked_tools,
        ):
            nodes = self.client.get("/api/admin/graph-runs/graph-1/node-runs?limit=10")
            tools = self.client.get("/api/admin/graph-runs/graph-1/tool-runs?limit=10")

        self.assertEqual(nodes.status_code, 200)
        self.assertEqual(tools.status_code, 200)
        mocked_nodes.assert_called_once_with(graph_run_id="graph-1", limit=10, offset=0)
        mocked_tools.assert_called_once_with(graph_run_id="graph-1", limit=10, offset=0)


if __name__ == "__main__":
    unittest.main()
