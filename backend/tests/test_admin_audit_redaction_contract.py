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

from app.application.admin.service import record_admin_audit_event
from app.application.errors import ValidationError
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary


class AdminAuditRedactionContractTest(unittest.TestCase):
    def _actor(self) -> AdminPrincipal:
        return AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="super_admin",
            permissions=["admin:read"],
        )

    def test_record_admin_audit_event_recursively_redacts_sensitive_payload(self) -> None:
        payload = {
            "safe_count": 3,
            "operator_note": "api_key=operator-note-secret",
            "api_key": "secret-api-key",
            "nested": {
                "authorization": "Bearer secret-token",
                "message": "raw learner message",
                "question": "raw learner question",
                "reasoning_content": "private chain of thought",
                "items": [
                    {"tool_input": "raw tool args"},
                    {"final_answer": "raw model answer"},
                    {"prompt": "raw model prompt"},
                    {"visible": "safe summary"},
                ],
            },
            "output_summary": "raw model output",
            "refresh_token": "refresh-secret",
        }

        with patch("app.application.admin.service.record_admin_audit_log") as mocked_record:
            record_admin_audit_event(
                actor=self._actor(),
                action="security.redaction_test",
                target_type="contract",
                target_id="audit-redaction",
                payload=payload,
            )

        redacted_payload = mocked_record.call_args.kwargs["payload"]
        encoded = str(redacted_payload)
        self.assertEqual(redacted_payload["safe_count"], 3)
        self.assertEqual(redacted_payload["operator_note"], "[redacted]")
        self.assertIn("safe summary", encoded)
        for sensitive_key in [
            "api_key",
            "authorization",
            "message",
            "question",
            "reasoning_content",
            "tool_input",
            "final_answer",
            "prompt",
            "output_summary",
            "refresh_token",
        ]:
            self.assertNotIn(sensitive_key, encoded)
        for secret in [
            "secret-api-key",
            "operator-note-secret",
            "secret-token",
            "raw learner message",
            "raw learner question",
            "private chain of thought",
            "raw tool args",
            "raw model answer",
            "raw model prompt",
            "raw model output",
            "refresh-secret",
        ]:
            self.assertNotIn(secret, encoded)

    def test_record_admin_audit_event_treats_non_object_payload_as_empty(self) -> None:
        with patch("app.application.admin.service.record_admin_audit_log") as mocked_record:
            record_admin_audit_event(
                actor=self._actor(),
                action="security.non_object_payload",
                target_type="contract",
                target_id="audit-redaction",
                payload=["message", {"api_key": "secret-token"}],  # type: ignore[arg-type]
            )

        self.assertEqual(mocked_record.call_args.kwargs["payload"], {})
        self.assertNotIn("secret-token", str(mocked_record.call_args.kwargs))
        self.assertNotIn("api_key", str(mocked_record.call_args.kwargs))

    def test_record_admin_audit_event_requires_traceable_actor_action_and_target(self) -> None:
        cases = [
            {
                "actor": AdminPrincipal(
                    user=AdminUserSummary(id="", email="admin@example.com", display_name="管理员", status="active"),
                    role="super_admin",
                    permissions=["admin:read"],
                ),
                "action": "user.update_status",
                "target_type": "user",
                "target_id": "user-1",
            },
            {
                "actor": self._actor(),
                "action": " ",
                "target_type": "user",
                "target_id": "user-1",
            },
            {
                "actor": self._actor(),
                "action": "user.update_status",
                "target_type": " ",
                "target_id": "user-1",
            },
            {
                "actor": self._actor(),
                "action": "user.update_status",
                "target_type": "user",
                "target_id": " ",
            },
        ]

        with patch("app.application.admin.service.record_admin_audit_log") as mocked_record:
            for case in cases:
                with self.subTest(case=case):
                    with self.assertRaises(ValidationError):
                        record_admin_audit_event(payload={}, **case)

        mocked_record.assert_not_called()


if __name__ == "__main__":
    unittest.main()
