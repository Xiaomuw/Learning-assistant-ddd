from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.admin.service import (
    get_admin_chat_async_job_detail,
    get_admin_graph_run_detail,
    get_admin_user_detail,
    list_admin_node_runs,
    list_admin_tool_runs,
)
from app.application.errors import NotFoundError


class AdminPathErrorSanitizationContractTest(unittest.TestCase):
    def test_admin_detail_not_found_errors_do_not_echo_sensitive_path_ids(self) -> None:
        cases = [
            (
                get_admin_user_detail,
                "app.application.admin.service.get_admin_user_detail_record",
                "/tmp/api_key-secret-token-user.json",
            ),
            (
                get_admin_chat_async_job_detail,
                "app.application.admin.service.get_admin_chat_async_job_record",
                "/tmp/api_key-secret-token-job.json",
            ),
            (
                get_admin_graph_run_detail,
                "app.application.admin.service.get_admin_graph_run_record",
                "/tmp/api_key-secret-token-graph.json",
            ),
        ]

        for fn, dependency_path, raw_id in cases:
            with self.subTest(fn=fn.__name__), patch(dependency_path, return_value=None):
                with self.assertRaises(NotFoundError) as caught:
                    fn(raw_id)

                message = str(caught.exception)
                self.assertIn("other", message)
                self.assertNotIn("secret-token", message)
                self.assertNotIn("api_key", message)
                self.assertNotIn("/tmp", message)

    def test_admin_child_run_not_found_errors_do_not_echo_sensitive_graph_ids(self) -> None:
        raw_graph_id = "/tmp/api_key-secret-token-graph.json"

        for fn in [list_admin_node_runs, list_admin_tool_runs]:
            with self.subTest(fn=fn.__name__), patch(
                "app.application.admin.service.get_admin_graph_run_record",
                return_value=None,
            ):
                with self.assertRaises(NotFoundError) as caught:
                    fn(graph_run_id=raw_graph_id)

                message = str(caught.exception)
                self.assertIn("other", message)
                self.assertNotIn("secret-token", message)
                self.assertNotIn("api_key", message)
                self.assertNotIn("/tmp", message)


if __name__ == "__main__":
    unittest.main()
