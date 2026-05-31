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


class AdminErrorMessageSanitizationTest(unittest.TestCase):
    def test_not_found_messages_sanitize_sensitive_target_ids(self) -> None:
        sensitive_id = "/tmp/api_key-secret-token.json"
        cases = [
            (
                "user",
                lambda: get_admin_user_detail(sensitive_id),
                "app.application.admin.service.get_admin_user_detail_record",
            ),
            (
                "chat-job",
                lambda: get_admin_chat_async_job_detail(sensitive_id),
                "app.application.admin.service.get_admin_chat_async_job_record",
            ),
            (
                "graph-detail",
                lambda: get_admin_graph_run_detail(sensitive_id),
                "app.application.admin.service.get_admin_graph_run_record",
            ),
            (
                "node-runs",
                lambda: list_admin_node_runs(graph_run_id=sensitive_id),
                "app.application.admin.service.get_admin_graph_run_record",
            ),
            (
                "tool-runs",
                lambda: list_admin_tool_runs(graph_run_id=sensitive_id),
                "app.application.admin.service.get_admin_graph_run_record",
            ),
        ]

        for name, call, patch_target in cases:
            with self.subTest(name=name):
                with patch(patch_target, return_value=None):
                    with self.assertRaises(NotFoundError) as raised:
                        call()

                message = str(raised.exception)
                self.assertIn("'other'", message)
                self.assertNotIn("secret-token", message)
                self.assertNotIn("api_key", message)
                self.assertNotIn("/tmp", message)

    def test_not_found_messages_preserve_safe_traceable_ids(self) -> None:
        with patch("app.application.admin.service.get_admin_graph_run_record", return_value=None):
            with self.assertRaises(NotFoundError) as raised:
                get_admin_graph_run_detail("graph-run:missing.1")

        self.assertIn("'graph-run:missing.1'", str(raised.exception))


if __name__ == "__main__":
    unittest.main()
