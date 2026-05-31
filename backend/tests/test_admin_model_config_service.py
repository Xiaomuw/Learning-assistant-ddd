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

from app.application.admin.service import update_admin_model_config
from app.shared.schemas.admin import AdminPrincipal, AdminUserSummary
from app.shared.schemas.contracts import ModelConfigSnapshot, ModelOptionRecord


class AdminModelConfigServiceTest(unittest.TestCase):
    def _actor(self) -> AdminPrincipal:
        return AdminPrincipal(
            user=AdminUserSummary(id="admin-user", email="admin@example.com", display_name="管理员", status="active"),
            role="super_admin",
            permissions=["admin:read", "model_config:write"],
        )

    def test_update_admin_model_config_uses_model_config_service_and_audits(self) -> None:
        actor = self._actor()
        config = ModelConfigSnapshot(
            current_model="z-ai/glm4.7",
            embedding_model="text-embedding-3-large",
            available_models=[
                ModelOptionRecord(id="z-ai/glm4.7", label="GLM 4.7", provider="Z.AI", family="GLM"),
            ],
            model_switching_enabled=True,
            model_switching_status="available",
            locked_model="llama3.3-70b-instruct",
        )

        with (
            patch("app.application.admin.service.update_active_chat_model", return_value=config) as mocked_update,
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = update_admin_model_config(actor=actor, chat_model="z-ai/glm4.7")

        self.assertEqual(result.current_model, "z-ai/glm4.7")
        self.assertTrue(result.model_switching_enabled)
        mocked_update.assert_called_once_with("z-ai/glm4.7")
        mocked_audit.assert_called_once_with(
            actor=actor,
            action="model_config.update_chat_model",
            target_type="model_config",
            target_id="chat_model",
            payload={
                "chat_model": "z-ai/glm4.7",
                "model_switching_enabled": True,
                "model_switching_status": "available",
            },
        )

    def test_update_admin_model_config_sanitizes_model_ids_in_response_and_audit(self) -> None:
        actor = self._actor()
        config = ModelConfigSnapshot(
            current_model="z-ai/secret-token",
            embedding_model="text-embedding-3-large",
            available_models=[],
            model_switching_enabled=True,
            model_switching_status="available api_key=secret-token",
            locked_model="/tmp/model-secret-token",
        )

        with (
            patch("app.application.admin.service.update_active_chat_model", return_value=config),
            patch("app.application.admin.service.record_admin_audit_event") as mocked_audit,
        ):
            result = update_admin_model_config(actor=actor, chat_model="z-ai/glm4.7")

        self.assertEqual(result.current_model, "other")
        self.assertEqual(result.model_switching_status, "other")
        self.assertEqual(result.locked_model, "other")
        self.assertNotIn("secret-token", str(result.model_dump()))
        audit_payload = mocked_audit.call_args.kwargs["payload"]
        self.assertEqual(audit_payload["chat_model"], "other")
        self.assertEqual(audit_payload["model_switching_status"], "other")
        self.assertNotIn("secret-token", str(audit_payload))
        self.assertNotIn("api_key", str(audit_payload))


if __name__ == "__main__":
    unittest.main()
