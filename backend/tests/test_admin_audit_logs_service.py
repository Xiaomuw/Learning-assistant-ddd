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

from app.application.admin.service import list_admin_audit_logs
from app.shared.schemas.admin import AdminAuditLogRecord


class AdminAuditLogsServiceTest(unittest.TestCase):
    def test_list_admin_audit_logs_redacts_payload_defensively(self) -> None:
        raw_record = AdminAuditLogRecord(
            id="audit-1",
            actor_user_id="admin-user",
            action="model_config.update",
            target_type="model_config",
            target_id="chat_model",
            payload={
                "chat_model": "safe-model",
                "api_key": "secret-key",
                "nested": {
                    "message": "raw learner message",
                    "reasoning_content": "hidden chain",
                },
            },
            created_at="2026-05-30T00:00:00+00:00",
        )

        with patch("app.application.admin.service.list_admin_audit_log_records", return_value=[raw_record]) as mocked_list:
            response = list_admin_audit_logs(actor_user_id="admin-user", limit=25)

        mocked_list.assert_called_once_with(actor_user_id="admin-user", limit=25)
        self.assertEqual(response.total, 1)
        self.assertEqual(response.logs[0].action, "model_config.update")
        self.assertIn("safe-model", str(response.logs[0].payload))
        self.assertNotIn("api_key", str(response.logs[0].payload))
        self.assertNotIn("message", str(response.logs[0].payload))
        self.assertNotIn("reasoning_content", str(response.logs[0].payload))
        self.assertNotIn("secret-key", str(response.logs[0].payload))
        self.assertNotIn("raw learner message", str(response.logs[0].payload))
        self.assertNotIn("hidden chain", str(response.logs[0].payload))


if __name__ == "__main__":
    unittest.main()
