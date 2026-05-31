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

from app.application.admin.service import re_evaluate_admin_mastery
from app.application.mastery.service import MasteryReevaluationResult
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary


class AdminMasteryServiceTest(unittest.TestCase):
    def _actor(self) -> AdminPrincipal:
        return AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="ops_admin",
            permissions=["admin:read", "mastery:write"],
        )

    def test_re_evaluate_admin_mastery_audits_safe_counts(self) -> None:
        actor = self._actor()
        result = MasteryReevaluationResult(
            user_id="u1",
            subject_id="network",
            run_id="admin-mastery:1",
            updated_count=2,
            snapshot_count=2,
            consumed_signal_count=3,
            warning_count=0,
        )

        with (
            patch("app.application.admin.service.trigger_mastery_re_evaluation", return_value=result) as mocked_trigger,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            response = re_evaluate_admin_mastery(actor=actor, user_id="u1", subject_id="network")

        self.assertEqual(response.updated_count, 2)
        self.assertEqual(response.snapshot_count, 2)
        mocked_trigger.assert_called_once_with(user_id="u1", subject_id="network")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="mastery.re_evaluate",
            target_type="user",
            target_id="u1",
            payload={
                "subject_id": "network",
                "run_id": "admin-mastery:1",
                "updated_count": 2,
                "snapshot_count": 2,
                "consumed_signal_count": 3,
                "warning_count": 0,
            },
        )
        self.assertNotIn("question", str(mocked_audit.call_args.kwargs["payload"]))

    def test_re_evaluate_admin_mastery_sanitizes_result_identifiers(self) -> None:
        actor = self._actor()
        result = MasteryReevaluationResult(
            user_id="u1 api_key=secret-token",
            subject_id="network api_key=secret-token",
            run_id="admin-mastery:secret-token",
            updated_count=2,
            snapshot_count=2,
            consumed_signal_count=3,
            warning_count=0,
        )

        with (
            patch("app.application.admin.service.trigger_mastery_re_evaluation", return_value=result),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            response = re_evaluate_admin_mastery(actor=actor, user_id="u1", subject_id="network")

        self.assertEqual(response.user_id, "other")
        self.assertEqual(response.subject_id, "other")
        self.assertEqual(response.run_id, "other")
        self.assertNotIn("secret-token", str(response.model_dump()))
        self.assertEqual(mocked_audit.call_args.kwargs["target_id"], "other")
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["subject_id"], "other")
        self.assertEqual(audit_payload["run_id"], "other")
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))


if __name__ == "__main__":
    unittest.main()
