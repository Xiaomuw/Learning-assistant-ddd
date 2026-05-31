from __future__ import annotations

import argparse
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

from scripts import smoke_backend


class BackendSmokeScriptTest(unittest.TestCase):
    def test_join_url_handles_slashes(self) -> None:
        self.assertEqual(
            smoke_backend._join_url("http://127.0.0.1:8000/", "/api/auth/me"),
            "http://127.0.0.1:8000/api/auth/me",
        )

    def test_temporary_email_is_cleanup_safe(self) -> None:
        email = smoke_backend._temporary_email()

        self.assertTrue(email.startswith("codex+auth-auto-smoke-"))
        self.assertTrue(email.endswith("@gmail.com"))
        smoke_backend._validate_generated_email(email)

    def test_existing_account_requires_password(self) -> None:
        args = argparse.Namespace(email="smoke@example.com", password="")

        with self.assertRaises(smoke_backend.SmokeFailure):
            smoke_backend._build_account(args)

    def test_generated_account_uses_smoke_database_url_when_database_url_missing(self) -> None:
        args = argparse.Namespace(database_url="postgresql+psycopg://user:pass@db/app")

        with patch.dict(os.environ, {}, clear=True):
            configured = smoke_backend._configure_database_url_for_generated_account(args)
            self.assertEqual(os.environ["DATABASE_URL"], "postgresql+psycopg://user:pass@db/app")

        self.assertEqual(configured, "postgresql+psycopg://user:pass@db/app")

    def test_generated_account_preserves_existing_database_url(self) -> None:
        args = argparse.Namespace(database_url="postgresql+psycopg://other:pass@db/app")

        with patch.dict(os.environ, {"DATABASE_URL": "postgresql+psycopg://existing/db"}, clear=True):
            configured = smoke_backend._configure_database_url_for_generated_account(args)

        self.assertEqual(configured, "postgresql+psycopg://existing/db")

    def test_wait_for_health_retries_until_ready(self) -> None:
        calls: list[str] = []

        def fake_request_json(*_args, **_kwargs):
            calls.append("health")
            if len(calls) == 1:
                raise smoke_backend.SmokeFailure("not ready")
            return {"status": "ok"}

        with patch.object(smoke_backend, "_request_json", side_effect=fake_request_json):
            smoke_backend._wait_for_health(
                object(),
                "http://127.0.0.1:8002",
                timeout=1,
                startup_timeout=1,
                sleep_seconds=0,
            )

        self.assertEqual(calls, ["health", "health"])


if __name__ == "__main__":
    unittest.main()
