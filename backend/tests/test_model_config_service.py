from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.model_config.service import get_model_health_snapshot, redact_model_health_error


class ModelConfigServiceTest(unittest.TestCase):
    def test_model_health_snapshot_uses_locked_model_when_switching_disabled(self) -> None:
        with (
            patch("app.application.model_config.service.is_model_switching_enabled", return_value=False),
            patch("app.application.model_config.service.get_locked_chat_model", return_value="llama3.3-70b-instruct"),
            patch("app.application.model_config.service.resolve_active_chat_model", return_value="llama3.3-70b-instruct") as mocked_resolve,
            patch(
                "app.application.model_config.service.get_model_profile",
                return_value=SimpleNamespace(supports_tool_calling=True, supports_structured_output=True),
            ),
            patch("app.application.model_config.service.validate_chat_model_access", return_value=(True, None)) as mocked_validate,
            patch("app.application.model_config.service.get_model_switching_status", return_value="development"),
        ):
            snapshot = get_model_health_snapshot("z-ai/glm4.7")

        self.assertEqual(snapshot.chat_model, "llama3.3-70b-instruct")
        self.assertTrue(snapshot.chat_model_ok)
        self.assertFalse(snapshot.model_switching_enabled)
        mocked_resolve.assert_called_once_with("llama3.3-70b-instruct")
        mocked_validate.assert_called_once_with("llama3.3-70b-instruct")

    def test_model_health_snapshot_uses_requested_model_when_switching_enabled(self) -> None:
        with (
            patch("app.application.model_config.service.is_model_switching_enabled", return_value=True),
            patch(
                "app.application.model_config.service.get_model_profile",
                return_value=SimpleNamespace(supports_tool_calling=False, supports_structured_output=True),
            ),
            patch("app.application.model_config.service.validate_chat_model_access", return_value=(False, "quota exceeded")) as mocked_validate,
            patch("app.application.model_config.service.get_model_switching_status", return_value="available"),
        ):
            snapshot = get_model_health_snapshot("z-ai/glm4.7")

        self.assertEqual(snapshot.chat_model, "z-ai/glm4.7")
        self.assertFalse(snapshot.chat_model_ok)
        self.assertEqual(snapshot.chat_model_error, "quota exceeded")
        self.assertTrue(snapshot.model_switching_enabled)
        self.assertFalse(snapshot.supports_tool_calling)
        mocked_validate.assert_called_once_with("z-ai/glm4.7")

    def test_redact_model_health_error_hides_known_access_keys(self) -> None:
        with patch.dict(
            os.environ,
            {
                "MODEL_ACCESS_KEY": "secret-token-for-test",
                "OPENAI_API_KEY": "secret-token-for-test",
            },
            clear=False,
        ):
            redacted = redact_model_health_error("bad token secret-token-for-test")

        self.assertEqual(redacted, "bad token [redacted]")


if __name__ == "__main__":
    unittest.main()
