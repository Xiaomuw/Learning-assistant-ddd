from __future__ import annotations

import inspect
import os
import sys
import unittest
from pathlib import Path
from typing import Any, get_args, get_origin

from pydantic import BaseModel, ValidationError

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.shared.schemas import admin as admin_schemas


FORBIDDEN_ADMIN_RESPONSE_FIELD_NAMES = {
    "access_token",
    "api_key",
    "api_keys",
    "authorization",
    "error_json",
    "final_answer",
    "langsmith_api_key",
    "password_hash",
    "provider_api_key",
    "raw_input",
    "raw_output",
    "raw_request",
    "reasoning_content",
    "refresh_token",
    "request_payload",
    "response_payload",
    "result_json",
    "secret",
    "tool_args",
    "tool_input",
}

ALLOWED_DYNAMIC_ADMIN_FIELDS = {
    ("AdminAuditLogRecord", "payload"),
    ("AdminQuestionImportRequest", "items"),
}


def _admin_output_models() -> dict[str, type[BaseModel]]:
    models: dict[str, type[BaseModel]] = {}
    for name, value in inspect.getmembers(admin_schemas, inspect.isclass):
        if not name.startswith("Admin") or name.endswith("Request"):
            continue
        if issubclass(value, BaseModel):
            models[name] = value
    return models


def _annotation_uses_any(annotation: object) -> bool:
    if annotation is Any:
        return True
    return any(_annotation_uses_any(item) for item in get_args(annotation))


class AdminSchemaSensitiveFieldsContractTest(unittest.TestCase):
    def test_admin_pydantic_models_forbid_unexpected_extra_fields(self) -> None:
        for name, model in inspect.getmembers(admin_schemas, inspect.isclass):
            if not name.startswith("Admin"):
                continue
            if not issubclass(model, BaseModel):
                continue
            with self.subTest(model=name):
                self.assertIs(model.model_config.get("extra"), "forbid")

        with self.assertRaises(ValidationError):
            admin_schemas.AdminUserStatusUpdateRequest(status="active", unexpected=True)
        with self.assertRaises(ValidationError):
            admin_schemas.AdminResourceSummary(total=0, by_status={}, unexpected=True)

    def test_admin_schema_dynamic_any_fields_are_explicitly_limited(self) -> None:
        discovered_dynamic_fields: set[tuple[str, str]] = set()
        for model_name, model in inspect.getmembers(admin_schemas, inspect.isclass):
            if not model_name.startswith("Admin") or not issubclass(model, BaseModel):
                continue
            for field_name, field in model.model_fields.items():
                if _annotation_uses_any(field.annotation):
                    discovered_dynamic_fields.add((model_name, field_name))

        self.assertEqual(discovered_dynamic_fields, ALLOWED_DYNAMIC_ADMIN_FIELDS)

    def test_admin_output_schemas_do_not_expose_raw_sensitive_field_names(self) -> None:
        models = _admin_output_models()

        self.assertIn("AdminMeResponse", models)
        self.assertIn("AdminAuditLogRecord", models)
        for model_name, model in models.items():
            with self.subTest(model=model_name):
                fields = set(model.model_fields)
                self.assertTrue(
                    fields.isdisjoint(FORBIDDEN_ADMIN_RESPONSE_FIELD_NAMES),
                    f"{model_name} exposes forbidden sensitive fields: "
                    f"{sorted(fields & FORBIDDEN_ADMIN_RESPONSE_FIELD_NAMES)}",
                )

    def test_audit_log_schema_uses_redacted_payload_not_raw_payload_variants(self) -> None:
        fields = set(admin_schemas.AdminAuditLogRecord.model_fields)

        self.assertIn("payload", fields)
        self.assertNotIn("request_payload", fields)
        self.assertNotIn("response_payload", fields)
        self.assertNotIn("tool_input", fields)
        self.assertNotIn("reasoning_content", fields)

    def test_admin_user_schemas_expose_only_safe_identity_and_counts(self) -> None:
        self.assertEqual(
            set(admin_schemas.AdminUserListItem.model_fields),
            {
                "id",
                "email",
                "display_name",
                "status",
                "created_at",
                "updated_at",
                "last_login_at",
                "is_admin",
                "admin_role",
            },
        )
        self.assertEqual(
            set(admin_schemas.AdminUserProfileSummary.model_fields),
            {
                "display_name",
                "agent_style_name",
                "onboarding_completed",
            },
        )
        self.assertEqual(
            set(admin_schemas.AdminUserDetailResponse.model_fields),
            {
                "user",
                "profile",
                "active_refresh_token_count",
                "chat_session_count",
                "chat_async_jobs",
            },
        )


if __name__ == "__main__":
    unittest.main()
