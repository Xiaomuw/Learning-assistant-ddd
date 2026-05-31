from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.shared.admin_redaction import (
    admin_key_is_sensitive,
    admin_value_is_sensitive,
    redact_admin_error_message,
    redact_admin_payload,
    safe_admin_endpoint,
    safe_admin_identifier,
    safe_admin_label,
    safe_admin_model_id,
    safe_admin_payload_keys,
    safe_admin_text,
)


class AdminRedactionSharedContractTest(unittest.TestCase):
    def test_sensitive_semantic_keys_are_shared_across_admin_paths(self) -> None:
        for key in [
            "api_key",
            "access_key",
            "modelKey",
            "database_url",
            "connection_string",
            "providerCredential",
            "privateKey",
            "dsn",
            "message",
            "question",
            "final_answer",
            "prompt",
            "tool_input",
            "output_summary",
            "reasoning_content",
        ]:
            self.assertTrue(admin_key_is_sensitive(key), key)

    def test_non_sensitive_words_containing_key_are_not_redacted(self) -> None:
        for key in ["monkey", "keyboard_layout", "turkey_count"]:
            self.assertFalse(admin_key_is_sensitive(key), key)

        payload = {
            "monkey": "safe animal label",
            "keyboard_layout": "us",
            "api_key": "secret",
        }

        redacted = redact_admin_payload(payload)

        self.assertEqual(redacted["monkey"], "safe animal label")
        self.assertEqual(redacted["keyboard_layout"], "us")
        self.assertIn("[redacted_key]", redacted)
        self.assertNotIn("api_key", redacted)

    def test_redact_admin_payload_recursively_hides_sensitive_semantic_values(self) -> None:
        payload = {
            "safe_count": 2,
            "message": "raw learner message",
            "operator_note": "api_key=secret-token",
            "notes": ["safe summary", "bearer secret-token", "sk-proj-1234567890abcdef"],
            "sk-proj-1234567890abcdef": "secret-shaped key",
            "nested": {
                "question": "raw question",
                "database_url": "postgresql://internal/db",
                "providerCredential": "opaque credential",
                "items": [
                    {"final_answer": "raw answer"},
                    {"visible": "safe summary"},
                ],
            },
        }

        redacted = redact_admin_payload(payload)

        self.assertEqual(redacted["safe_count"], 2)
        self.assertEqual(redacted["operator_note"], "[redacted]")
        self.assertEqual(redacted["notes"], ["safe summary", "[redacted]", "[redacted]"])
        self.assertIn("safe summary", str(redacted))
        self.assertNotIn("message", str(redacted))
        self.assertNotIn("api_key", str(redacted))
        self.assertNotIn("secret-token", str(redacted))
        self.assertNotIn("sk-proj", str(redacted))
        self.assertNotIn("secret-shaped key", str(redacted))
        self.assertNotIn("question", str(redacted))
        self.assertNotIn("final_answer", str(redacted))
        self.assertNotIn("database_url", str(redacted))
        self.assertNotIn("providerCredential", str(redacted))
        self.assertNotIn("postgresql://internal/db", str(redacted))
        self.assertNotIn("opaque credential", str(redacted))
        self.assertNotIn("raw learner message", str(redacted))
        self.assertNotIn("raw question", str(redacted))
        self.assertNotIn("raw answer", str(redacted))

    def test_safe_admin_payload_keys_collapses_duplicate_redacted_keys(self) -> None:
        keys = safe_admin_payload_keys(
            {
                "api_key": "secret",
                "message": "raw message",
                "question": "raw question",
                "database_url": "postgresql://internal/db",
                "connection_string": "postgresql://internal/db",
                "providerCredential": "opaque credential",
                "sk-proj-1234567890abcdef": "secret-shaped key",
                "route": "qagraph",
            }
        )

        self.assertEqual(keys, ["[redacted_key]", "route"])

    def test_safe_admin_payload_keys_treats_non_object_payloads_as_empty_summary(self) -> None:
        for payload in [None, [], ["api_key"], "raw message", 42]:
            with self.subTest(payload=payload):
                self.assertEqual(safe_admin_payload_keys(payload), [])

    def test_admin_value_is_sensitive_detects_common_secret_shapes(self) -> None:
        for value in [
            "sk-proj-1234567890abcdef",
            "github_pat_1234567890abcdefABCDEF",
            "ghp_1234567890abcdefABCDEF",
            "xoxb-1234567890-abcdEF",
            "AKIA1234567890ABCDEF",
            "ASIA1234567890ABCDEF",
            "AIza" + "A" * 35,
            "sk_live_1234567890abcdefABCDEF",
            "postgresql://admin:plainpass@db.internal:5432/app",
            "-----BEGIN PRIVATE KEY-----",
            "eyJhbGciOiJIUzI1NiIsInR5cCI.eyJzdWIiOiJhZG1pbiIsImlhdCI.abcdef1234567890",
        ]:
            with self.subTest(value=value):
                self.assertTrue(admin_value_is_sensitive(value))

        self.assertFalse(admin_value_is_sensitive("Learning Assistant"))

    def test_safe_admin_label_preserves_short_machine_labels_only(self) -> None:
        self.assertEqual(safe_admin_label(" completed "), "completed")
        self.assertEqual(safe_admin_label("realtime_or_fresh"), "realtime_or_fresh")
        self.assertEqual(safe_admin_label("provider-error"), "provider-error")
        self.assertEqual(safe_admin_label(""), "unknown")
        self.assertEqual(safe_admin_label("", empty=""), "")
        self.assertEqual(safe_admin_label("failed api_key=secret-token"), "other")
        self.assertEqual(safe_admin_label("secret-token"), "other")
        self.assertEqual(safe_admin_label("sk-proj-1234567890abcdef"), "other")
        self.assertEqual(safe_admin_label("x" * 65), "other")

    def test_safe_admin_identifier_preserves_traceable_ids_without_sensitive_semantics(self) -> None:
        self.assertEqual(safe_admin_identifier(" admin-mastery:1 "), "admin-mastery:1")
        self.assertEqual(safe_admin_identifier("run.2026-05-31"), "run.2026-05-31")
        self.assertEqual(safe_admin_identifier(""), "")
        self.assertEqual(safe_admin_identifier("admin-mastery:secret-token"), "other")
        self.assertEqual(safe_admin_identifier("sk-proj-1234567890abcdef"), "other")
        self.assertEqual(safe_admin_identifier("/tmp/import.json"), "other")
        self.assertEqual(safe_admin_identifier("x" * 161), "other")

    def test_safe_admin_model_id_preserves_provider_model_ids_only(self) -> None:
        self.assertEqual(safe_admin_model_id(" z-ai/glm4.7 "), "z-ai/glm4.7")
        self.assertEqual(safe_admin_model_id("llama3.3-70b-instruct"), "llama3.3-70b-instruct")
        self.assertEqual(safe_admin_model_id(""), "")
        self.assertEqual(safe_admin_model_id("/tmp/model-secret-token"), "other")
        self.assertEqual(safe_admin_model_id("https://example.com/model"), "other")
        self.assertEqual(safe_admin_model_id("z-ai/secret-token"), "other")
        self.assertEqual(safe_admin_model_id("sk-proj-1234567890abcdef"), "other")

    def test_safe_admin_endpoint_returns_origin_without_sensitive_parts(self) -> None:
        self.assertEqual(safe_admin_endpoint(" https://api.smith.langchain.com/path "), "https://api.smith.langchain.com")
        self.assertEqual(safe_admin_endpoint("http://localhost:1984/status"), "http://localhost:1984")
        self.assertEqual(safe_admin_endpoint("api.smith.langchain.com"), "api.smith.langchain.com")
        self.assertEqual(safe_admin_endpoint(""), "")
        self.assertEqual(safe_admin_endpoint("https://user:pass@api.smith.langchain.com"), "other")
        self.assertEqual(safe_admin_endpoint("https://api.smith.langchain.com?token=secret"), "other")
        self.assertEqual(safe_admin_endpoint("https://api.smith.langchain.com?x=sk-proj-1234567890abcdef"), "other")
        self.assertEqual(safe_admin_endpoint("sk-proj-1234567890abcdef.example.com"), "other")
        self.assertEqual(safe_admin_endpoint("file:///tmp/langsmith"), "other")

    def test_safe_admin_text_preserves_display_text_unless_sensitive(self) -> None:
        self.assertEqual(safe_admin_text(" 数据结构与算法 "), "数据结构与算法")
        self.assertEqual(safe_admin_text("notebook deleted"), "notebook deleted")
        self.assertEqual(safe_admin_text("secret-token 知识库"), "[redacted]")
        self.assertEqual(safe_admin_text("bad bearer credential"), "[redacted]")
        self.assertEqual(safe_admin_text("sk-proj-1234567890abcdef"), "[redacted]")
        self.assertEqual(safe_admin_text("postgresql://admin:plainpass@db.internal:5432/app"), "[redacted]")
        self.assertEqual(safe_admin_text("-----BEGIN PRIVATE KEY-----"), "[redacted]")
        self.assertEqual(safe_admin_text("eyJhbGciOiJIUzI1NiIsInR5cCI.eyJzdWIiOiJhZG1pbiIsImlhdCI.abcdef1234567890"), "[redacted]")
        self.assertEqual(safe_admin_text("x" * 12, max_chars=8), "xxxxxxxx...")
        self.assertEqual(safe_admin_text(None), "")

    def test_admin_error_messages_are_not_exposed(self) -> None:
        self.assertEqual(redact_admin_error_message("provider timeout for raw question"), "[redacted]")
        self.assertEqual(redact_admin_error_message(""), "")
        self.assertEqual(redact_admin_error_message(None), "")


if __name__ == "__main__":
    unittest.main()
