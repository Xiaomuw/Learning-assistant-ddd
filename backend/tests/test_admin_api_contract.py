from __future__ import annotations

import inspect
import os
import re
import sys
import unittest
from pathlib import Path

from fastapi.routing import APIRoute
from pydantic import BaseModel

BACKEND_ROOT = Path(__file__).resolve().parents[1]
PROJECT_ROOT = BACKEND_ROOT.parent
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.interfaces.api.admin import router as admin_router
from app.shared.schemas import admin as admin_schemas


ADMIN_CONTRACT = PROJECT_ROOT / "contracts" / "admin-api.openapi.yaml"
PUBLIC_CONTRACT = PROJECT_ROOT / "contracts" / "public-api.openapi.yaml"
GENERATED_PUBLIC_CONTRACT_DIRS = (
    PROJECT_ROOT / "contracts" / "generated" / "typescript",
    PROJECT_ROOT / "contracts" / "generated" / "python",
)

EXPECTED_ADMIN_PATHS = {
    "/admin/me",
    "/admin/dashboard",
    "/admin/audit-logs",
    "/admin/users",
    "/admin/users/{user_id}",
    "/admin/users/{user_id}/status",
    "/admin/users/{user_id}/refresh-tokens/revoke",
    "/admin/users/{user_id}/mastery/re-evaluate",
    "/admin/chat-async-jobs",
    "/admin/chat-async-jobs/{job_id}",
    "/admin/chat-async-jobs/{job_id}/retry",
    "/admin/graph-runs",
    "/admin/graph-runs/{graph_run_id}",
    "/admin/graph-runs/{graph_run_id}/node-runs",
    "/admin/graph-runs/{graph_run_id}/tool-runs",
    "/admin/system/model",
    "/admin/system/model/health",
    "/admin/system/langsmith/health",
    "/admin/notebooks",
    "/admin/notebooks/{subject_id}",
    "/admin/notebooks/{subject_id}/knowledge/status",
    "/admin/notebooks/{subject_id}/knowledge/generate",
    "/admin/notebooks/{subject_id}/knowledge/rebuild",
    "/admin/questions/import",
    "/admin/questions/{question_id}/retire",
}

EXPECTED_ADMIN_METHODS = {
    "/admin/me": {"GET"},
    "/admin/dashboard": {"GET"},
    "/admin/audit-logs": {"GET"},
    "/admin/users": {"GET"},
    "/admin/users/{user_id}": {"GET"},
    "/admin/users/{user_id}/status": {"POST"},
    "/admin/users/{user_id}/refresh-tokens/revoke": {"POST"},
    "/admin/users/{user_id}/mastery/re-evaluate": {"POST"},
    "/admin/chat-async-jobs": {"GET"},
    "/admin/chat-async-jobs/{job_id}": {"GET"},
    "/admin/chat-async-jobs/{job_id}/retry": {"POST"},
    "/admin/graph-runs": {"GET"},
    "/admin/graph-runs/{graph_run_id}": {"GET"},
    "/admin/graph-runs/{graph_run_id}/node-runs": {"GET"},
    "/admin/graph-runs/{graph_run_id}/tool-runs": {"GET"},
    "/admin/system/model": {"POST"},
    "/admin/system/model/health": {"GET"},
    "/admin/system/langsmith/health": {"GET"},
    "/admin/notebooks": {"GET", "POST"},
    "/admin/notebooks/{subject_id}": {"PUT", "DELETE"},
    "/admin/notebooks/{subject_id}/knowledge/status": {"GET"},
    "/admin/notebooks/{subject_id}/knowledge/generate": {"POST"},
    "/admin/notebooks/{subject_id}/knowledge/rebuild": {"POST"},
    "/admin/questions/import": {"POST"},
    "/admin/questions/{question_id}/retire": {"POST"},
}


def _contract_paths(text: str) -> set[str]:
    return set(re.findall(r"^  (/admin/[^:]+):$", text, flags=re.MULTILINE))


def _contract_methods_by_path(text: str) -> dict[str, set[str]]:
    methods_by_path: dict[str, set[str]] = {}
    current_path: str | None = None
    for line in text.splitlines():
        path_match = re.match(r"^  (/admin/[^:]+):$", line)
        if path_match:
            current_path = path_match.group(1)
            methods_by_path[current_path] = set()
            continue
        method_match = re.match(r"^    (get|post|put|patch|delete):$", line)
        if current_path and method_match:
            methods_by_path[current_path].add(method_match.group(1).upper())
    return methods_by_path


def _contract_request_body_refs_by_route(text: str) -> dict[tuple[str, str], str]:
    refs: dict[tuple[str, str], str] = {}
    path_matches = list(re.finditer(r"^  (/admin/[^:]+):\n", text, flags=re.MULTILINE))
    for path_index, path_match in enumerate(path_matches):
        path = path_match.group(1)
        path_end = path_matches[path_index + 1].start() if path_index + 1 < len(path_matches) else text.find("\ncomponents:")
        path_block = text[path_match.end():path_end]
        method_matches = list(re.finditer(r"^    (get|post|put|patch|delete):\n", path_block, flags=re.MULTILINE))
        for method_index, method_match in enumerate(method_matches):
            method = method_match.group(1).upper()
            method_end = method_matches[method_index + 1].start() if method_index + 1 < len(method_matches) else len(path_block)
            method_block = path_block[method_match.end():method_end]
            if "\n      requestBody:\n" not in method_block:
                continue
            request_block = method_block.split("\n      requestBody:\n", 1)[1].split("\n      responses:\n", 1)[0]
            ref_match = re.search(r'\$ref: "#/components/schemas/([A-Za-z][A-Za-z0-9_]*)"', request_block)
            if ref_match:
                refs[(method, path)] = ref_match.group(1)
    return refs


def _schema_block(text: str, schema_name: str) -> str:
    match = re.search(
        rf"^    {re.escape(schema_name)}:\n(?P<body>(?:^      .*\n|^        .*\n|^          .*\n|^            .*\n|^              .*\n|^                .*\n)*)",
        text,
        flags=re.MULTILINE,
    )
    if not match:
        raise AssertionError(f"Schema {schema_name} not found")
    return match.group(0)


def _schemas_section(text: str) -> str:
    marker = "  schemas:\n"
    if marker not in text:
        raise AssertionError("components.schemas section not found")
    return text.split(marker, 1)[1]


def _schema_blocks(text: str) -> dict[str, str]:
    schema_text = _schemas_section(text)
    matches = list(re.finditer(r"^    ([A-Za-z][A-Za-z0-9_]*):\n", schema_text, flags=re.MULTILINE))
    blocks: dict[str, str] = {}
    for index, match in enumerate(matches):
        name = match.group(1)
        end = matches[index + 1].start() if index + 1 < len(matches) else len(schema_text)
        blocks[name] = schema_text[match.start():end]
    return blocks


def _schema_property_names(block: str) -> set[str]:
    if "\n      properties:\n" not in block:
        return set()
    properties_text = block.split("\n      properties:\n", 1)[1]
    return set(re.findall(r"^        ([A-Za-z_][A-Za-z0-9_]*):$", properties_text, flags=re.MULTILINE))


def _router_paths() -> set[str]:
    return {
        route.path
        for route in admin_router.router.routes
        if isinstance(route, APIRoute) and route.path.startswith("/admin/")
    }


def _router_methods_by_path() -> dict[str, set[str]]:
    methods_by_path: dict[str, set[str]] = {}
    for route in admin_router.router.routes:
        if isinstance(route, APIRoute) and route.path.startswith("/admin/"):
            methods_by_path.setdefault(route.path, set()).update(set(route.methods or set()) - {"HEAD", "OPTIONS"})
    return methods_by_path


def _router_request_body_models_by_route() -> dict[tuple[str, str], str]:
    body_models: dict[tuple[str, str], str] = {}
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        body_type = getattr(route.body_field, "type_", None) if route.body_field is not None else None
        if inspect.isclass(body_type) and issubclass(body_type, BaseModel):
            for method in set(route.methods or set()) - {"HEAD", "OPTIONS"}:
                body_models[(method, route.path)] = body_type.__name__
    return body_models


def _router_request_body_model_classes_by_route() -> dict[tuple[str, str], type[BaseModel]]:
    body_models: dict[tuple[str, str], type[BaseModel]] = {}
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        body_type = getattr(route.body_field, "type_", None) if route.body_field is not None else None
        if inspect.isclass(body_type) and issubclass(body_type, BaseModel):
            for method in set(route.methods or set()) - {"HEAD", "OPTIONS"}:
                body_models[(method, route.path)] = body_type
    return body_models


def _router_bodyless_post_route_dependency_calls() -> dict[tuple[str, str], set[object]]:
    dependency_calls: dict[tuple[str, str], set[object]] = {}
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        methods = set(route.methods or set()) - {"HEAD", "OPTIONS"}
        if "POST" not in methods or route.body_field is not None:
            continue
        dependency_calls[("POST", route.path)] = {
            dependency.call for dependency in route.dependant.dependencies
        }
    return dependency_calls


def _router_response_model_names() -> set[str]:
    names: set[str] = set()
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        response_model = route.response_model
        if inspect.isclass(response_model) and issubclass(response_model, BaseModel):
            names.add(response_model.__name__)
    return names


def _router_response_model_classes_by_route() -> dict[tuple[str, str], type[BaseModel]]:
    response_models: dict[tuple[str, str], type[BaseModel]] = {}
    for route in admin_router.router.routes:
        if not isinstance(route, APIRoute) or not route.path.startswith("/admin/"):
            continue
        response_model = route.response_model
        if inspect.isclass(response_model) and issubclass(response_model, BaseModel):
            for method in set(route.methods or set()) - {"HEAD", "OPTIONS"}:
                response_models[(method, route.path)] = response_model
    return response_models


def _admin_contract_schema_names(text: str) -> set[str]:
    return set(re.findall(r"^    ([A-Za-z][A-Za-z0-9_]*):\n", _schemas_section(text), flags=re.MULTILINE))


class AdminApiContractTest(unittest.TestCase):
    def test_admin_contract_is_separate_and_covers_current_admin_routes(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")

        self.assertIn("Learning Assistant Admin API", text)
        self.assertEqual(_contract_paths(text), EXPECTED_ADMIN_PATHS)
        self.assertIn("servers:\n  - url: /api", text)
        self.assertIn("cookieAuth", text)

    def test_admin_contract_paths_match_registered_admin_router(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")

        self.assertEqual(_contract_paths(text), _router_paths())

    def test_admin_contract_methods_match_registered_admin_router(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")

        self.assertEqual(_contract_methods_by_path(text), _router_methods_by_path())

    def test_admin_contract_request_bodies_match_registered_router_body_models(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")

        self.assertEqual(_contract_request_body_refs_by_route(text), _router_request_body_models_by_route())

    def test_registered_admin_request_body_models_forbid_extra_fields(self) -> None:
        body_models = _router_request_body_model_classes_by_route()

        self.assertTrue(body_models)
        for route_key, model in body_models.items():
            with self.subTest(route=route_key, model=model.__name__):
                self.assertIs(model.model_config.get("extra"), "forbid")

    def test_registered_admin_request_body_models_are_admin_request_schemas(self) -> None:
        body_models = _router_request_body_model_classes_by_route()

        self.assertTrue(body_models)
        for route_key, model in body_models.items():
            with self.subTest(route=route_key, model=model.__name__):
                self.assertEqual(model.__module__, admin_schemas.__name__)
                self.assertTrue(model.__name__.startswith("Admin"))
                self.assertTrue(model.__name__.endswith("Request"))

    def test_bodyless_admin_post_routes_reject_unexpected_request_bodies(self) -> None:
        dependency_calls = _router_bodyless_post_route_dependency_calls()

        self.assertEqual(
            set(dependency_calls),
            {
                ("POST", "/admin/users/{user_id}/refresh-tokens/revoke"),
                ("POST", "/admin/chat-async-jobs/{job_id}/retry"),
                ("POST", "/admin/notebooks/{subject_id}/knowledge/generate"),
                ("POST", "/admin/questions/{question_id}/retire"),
            },
        )
        for route_key, calls in dependency_calls.items():
            with self.subTest(route=route_key):
                self.assertIn(admin_router.reject_unexpected_admin_request_body, calls)

    def test_admin_contract_schemas_cover_registered_router_response_models(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        contract_schema_names = _admin_contract_schema_names(text)
        response_model_names = _router_response_model_names()

        self.assertTrue(response_model_names)
        self.assertEqual(response_model_names - contract_schema_names, set())

    def test_registered_admin_response_models_are_strict_admin_schemas(self) -> None:
        response_models = _router_response_model_classes_by_route()

        self.assertTrue(response_models)
        for route_key, model in response_models.items():
            with self.subTest(route=route_key, model=model.__name__):
                self.assertEqual(model.__module__, admin_schemas.__name__)
                self.assertIs(model.model_config.get("extra"), "forbid")

    def test_admin_contract_response_schemas_resolve_to_existing_admin_pydantic_models(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        pydantic_model_names = {
            name
            for name, value in inspect.getmembers(admin_schemas, inspect.isclass)
            if name.startswith("Admin")
            and issubclass(value, BaseModel)
        }
        response_schema_names = {
            name
            for name in _admin_contract_schema_names(text)
            if name.startswith("Admin") and name.endswith("Response")
        }

        self.assertTrue(response_schema_names)
        self.assertEqual(response_schema_names - pydantic_model_names, set())

    def test_admin_contract_response_schema_fields_match_pydantic_models(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        blocks = _schema_blocks(text)
        pydantic_models = {
            name: value
            for name, value in inspect.getmembers(admin_schemas, inspect.isclass)
            if name.startswith("Admin")
            and name.endswith("Response")
            and issubclass(value, BaseModel)
        }

        self.assertTrue(pydantic_models)
        for model_name, model in pydantic_models.items():
            with self.subTest(model=model_name):
                self.assertIn(model_name, blocks)
                self.assertEqual(_schema_property_names(blocks[model_name]), set(model.model_fields))

    def test_admin_contract_request_schemas_resolve_to_existing_admin_pydantic_models(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        pydantic_model_names = {
            name
            for name, value in inspect.getmembers(admin_schemas, inspect.isclass)
            if name.startswith("Admin")
            and name.endswith("Request")
            and issubclass(value, BaseModel)
        }
        request_schema_names = {
            name
            for name in _admin_contract_schema_names(text)
            if name.startswith("Admin") and name.endswith("Request")
        }

        self.assertTrue(request_schema_names)
        self.assertEqual(request_schema_names - pydantic_model_names, set())
        self.assertEqual(pydantic_model_names - request_schema_names, set())

    def test_admin_contract_request_schema_fields_match_pydantic_models(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        blocks = _schema_blocks(text)
        pydantic_models = {
            name: value
            for name, value in inspect.getmembers(admin_schemas, inspect.isclass)
            if name.startswith("Admin")
            and name.endswith("Request")
            and issubclass(value, BaseModel)
        }

        self.assertTrue(pydantic_models)
        for model_name, model in pydantic_models.items():
            with self.subTest(model=model_name):
                self.assertIn(model_name, blocks)
                self.assertEqual(_schema_property_names(blocks[model_name]), set(model.model_fields))

    def test_admin_contract_and_router_keep_expected_read_write_methods(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")

        self.assertEqual(set(EXPECTED_ADMIN_METHODS), EXPECTED_ADMIN_PATHS)
        self.assertEqual(_contract_methods_by_path(text), EXPECTED_ADMIN_METHODS)
        self.assertEqual(_router_methods_by_path(), EXPECTED_ADMIN_METHODS)

    def test_registered_admin_routes_are_excluded_from_fastapi_public_schema(self) -> None:
        for route in admin_router.router.routes:
            if isinstance(route, APIRoute) and route.path.startswith("/admin/"):
                self.assertFalse(route.include_in_schema, route.path)

    def test_public_contract_does_not_include_admin_routes(self) -> None:
        text = PUBLIC_CONTRACT.read_text(encoding="utf-8")

        self.assertNotIn("/admin/", text)
        self.assertNotIn("/api/admin", text)

    def test_public_generated_contract_artifacts_do_not_include_admin_routes(self) -> None:
        generated_text = "\n".join(
            path.read_text(encoding="utf-8")
            for directory in GENERATED_PUBLIC_CONTRACT_DIRS
            for path in directory.rglob("*")
            if path.is_file() and path.suffix in {".py", ".pyi", ".ts", ".json"}
        )

        self.assertNotIn("/admin/", generated_text)
        self.assertNotIn("/api/admin", generated_text)
        self.assertNotIn("AdminMeResponse", generated_text)
        self.assertNotIn("AdminDashboardResponse", generated_text)

    def test_admin_contract_documents_sensitive_payload_boundaries(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")

        for forbidden in ["API_KEY", "LANGSMITH_API_KEY", "reasoning_content", "tool_input"]:
            self.assertNotIn(f"{forbidden}: {{", text)
        self.assertIn("Redacted payload only", text)
        self.assertIn("sensitive key names are folded to [redacted_key]", text)
        self.assertIn("no raw tool input", text)
        self.assertIn("never includes provider API key values", text)
        self.assertIn("raw provider error text", text)
        self.assertIn("raw embedding provider error text", text)

    def test_admin_contract_schema_names_are_unique(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        names = re.findall(r"^    ([A-Za-z][A-Za-z0-9_]*):\n", _schemas_section(text), flags=re.MULTILINE)
        duplicates = sorted({name for name in names if names.count(name) > 1})

        self.assertEqual(duplicates, [])

    def test_admin_output_contract_schemas_do_not_use_loose_top_level_objects(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        loose_admin_outputs = sorted(
            name
            for name, block in _schema_blocks(text).items()
            if name.startswith("Admin")
            and not name.endswith("Request")
            and "\n      additionalProperties: true" in block
        )

        self.assertEqual(loose_admin_outputs, [])

    def test_admin_audit_and_health_contracts_use_strict_safe_outer_shapes(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        audit_record = _schema_block(text, "AdminAuditLogRecord")
        audit_list = _schema_block(text, "AdminAuditLogListResponse")
        model_health = _schema_block(text, "AdminModelHealthResponse")
        langsmith_health = _schema_block(text, "AdminLangSmithHealthResponse")

        self.assertIn("required: [id, actor_user_id, action, target_type, payload, created_at]", audit_record)
        self.assertIn("additionalProperties: false", audit_record)
        self.assertIn("payload:", audit_record)
        self.assertIn("Redacted payload only", audit_record)
        self.assertIn("required: [total, logs]", audit_list)
        self.assertIn('$ref: "#/components/schemas/AdminAuditLogRecord"', audit_list)
        self.assertIn("additionalProperties: false", audit_list)

        self.assertIn("required: [chat_model, chat_model_ok, model_switching_enabled, model_switching_status, supports_tool_calling, supports_structured_output]", model_health)
        self.assertIn("chat_model_error:", model_health)
        self.assertIn("Redacted error message only", model_health)
        self.assertIn("additionalProperties: false", model_health)

        self.assertIn("required: [status, enabled, project, endpoint, has_api_key, sdk_available, client_ready, langchain_tracing_v2]", langsmith_health)
        self.assertIn("has_api_key:", langsmith_health)
        self.assertIn("Boolean presence flag only", langsmith_health)
        self.assertIn("additionalProperties: false", langsmith_health)

        for block in [audit_record, audit_list, model_health, langsmith_health]:
            for forbidden in [
                "\n        api_key:",
                "\n        provider_api_key:",
                "\n        langsmith_api_key:",
                "\n        secret:",
                "\n        raw_error:",
                "\n        raw_provider_error:",
                "\n        reasoning_content:",
                "\n        tool_input:",
            ]:
                self.assertNotIn(forbidden, block)

    def test_admin_dashboard_and_notebook_contracts_expose_only_counts_status_and_redacted_health(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        resource = _schema_block(text, "AdminResourceSummary")
        dashboard = _schema_block(text, "AdminDashboardResponse")
        notebook = _schema_block(text, "AdminNotebookKnowledgeStatus")
        notebook_list = _schema_block(text, "AdminNotebookStatusListResponse")

        self.assertIn("required: [total, by_status]", resource)
        self.assertIn("by_status:", resource)
        self.assertIn("additionalProperties: false", resource)
        self.assertIn("required: [generated_at, users, notebooks, chat_async_jobs, graph_runs, node_runs, tool_runs]", dashboard)
        for field in ["users", "notebooks", "chat_async_jobs", "graph_runs", "node_runs", "tool_runs"]:
            self.assertIn(f"{field}:", dashboard)
            self.assertIn('$ref: "#/components/schemas/AdminResourceSummary"', dashboard)
        self.assertIn("additionalProperties: false", dashboard)

        self.assertIn("required: [subject_id]", notebook)
        self.assertIn("doc_count:", notebook)
        self.assertIn("chapter_count:", notebook)
        self.assertIn("question_count:", notebook)
        self.assertIn("embedding_model_error:", notebook)
        self.assertIn("Redacted embedding health error only", notebook)
        self.assertIn("retrieval_ready:", notebook)
        self.assertIn("additionalProperties: false", notebook)
        self.assertIn("required: [total, notebooks]", notebook_list)
        self.assertIn('$ref: "#/components/schemas/AdminNotebookKnowledgeStatus"', notebook_list)
        self.assertIn("additionalProperties: false", notebook_list)

        for block in [resource, dashboard, notebook, notebook_list]:
            for forbidden in [
                "\n        content_text:",
                "\n        raw_content:",
                "\n        chunk_text:",
                "\n        source_text:",
                "\n        embedding_vector:",
                "\n        api_key:",
                "\n        provider_api_key:",
                "\n        raw_error:",
                "\n        raw_provider_error:",
                "\n        request_payload:",
                "\n        result_json:",
                "\n        reasoning_content:",
                "\n        tool_input:",
            ]:
                self.assertNotIn(forbidden, block)

    def test_admin_user_detail_contract_uses_safe_nested_summary_schema(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        detail = _schema_block(text, "AdminUserDetailResponse")
        user = _schema_block(text, "AdminUserListItem")
        profile = _schema_block(text, "AdminUserProfileSummary")
        status_request = _schema_block(text, "AdminUserStatusUpdateRequest")

        self.assertIn("required: [user, profile, active_refresh_token_count, chat_session_count, chat_async_jobs]", detail)
        self.assertIn('$ref: "#/components/schemas/AdminUserListItem"', detail)
        self.assertIn('$ref: "#/components/schemas/AdminUserProfileSummary"', detail)
        self.assertIn('$ref: "#/components/schemas/AdminResourceSummary"', detail)
        self.assertIn("additionalProperties: false", detail)
        self.assertIn("enum: [active, disabled]", user)
        self.assertIn("enum: [active, disabled]", status_request)
        self.assertIn("agent_style_name:", profile)
        self.assertIn("onboarding_completed:", profile)

        for block in [detail, user, profile]:
            for forbidden in [
                "password_hash",
                "refresh_token:",
                "refresh_tokens:",
                "token_hash",
                "request_payload",
                "result_json",
                "error_json",
                "final_answer",
                "messages",
            ]:
                self.assertNotIn(forbidden, block)

    def test_admin_chat_job_contract_exposes_only_redacted_summaries_and_keys(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        detail = _schema_block(text, "AdminChatAsyncJobDetailResponse")
        item = _schema_block(text, "AdminChatAsyncJobListItem")
        list_response = _schema_block(text, "AdminChatAsyncJobListResponse")

        self.assertIn("required: [job, request_payload_keys, result_keys, error_keys]", detail)
        self.assertIn('$ref: "#/components/schemas/AdminChatAsyncJobListItem"', detail)
        self.assertIn("request_payload_keys:", detail)
        self.assertIn("result_keys:", detail)
        self.assertIn("error_keys:", detail)
        self.assertIn("additionalProperties: false", detail)
        self.assertIn("additionalProperties: false", item)
        self.assertIn("additionalProperties: false", list_response)
        self.assertIn("has_request_payload:", item)
        self.assertIn("has_result:", item)
        self.assertIn("has_error:", item)
        self.assertIn("final_answer_chars:", item)
        self.assertIn("Character count only; no raw final answer text.", item)
        self.assertIn("Redacted error message only", item)

        for block in [detail, item, list_response]:
            for forbidden in [
                "\n        request_payload:",
                "\n        result_json:",
                "\n        error_json:",
                "\n        final_answer:",
                "\n        messages:",
                "\n        tool_input:",
                "\n        reasoning_content:",
            ]:
                self.assertNotIn(forbidden, block)

    def test_admin_graph_and_tool_contract_exposes_only_summary_flags_counts_and_keys(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        graph_detail = _schema_block(text, "AdminGraphRunDetailResponse")
        graph_item = _schema_block(text, "AdminGraphRunListItem")
        graph_list = _schema_block(text, "AdminGraphRunListResponse")
        node_item = _schema_block(text, "AdminNodeRunListItem")
        node_list = _schema_block(text, "AdminNodeRunListResponse")
        tool_item = _schema_block(text, "AdminToolRunListItem")
        tool_list = _schema_block(text, "AdminToolRunListResponse")

        self.assertIn("required: [graph_run, metadata_keys, inputs_summary_keys, outputs_summary_keys]", graph_detail)
        self.assertIn('$ref: "#/components/schemas/AdminGraphRunListItem"', graph_detail)
        self.assertIn("metadata_keys:", graph_detail)
        self.assertIn("inputs_summary_keys:", graph_detail)
        self.assertIn("outputs_summary_keys:", graph_detail)
        self.assertIn("has_metadata:", graph_item)
        self.assertIn("has_inputs_summary:", graph_item)
        self.assertIn("has_outputs_summary:", graph_item)
        self.assertIn("node_run_count:", graph_item)
        self.assertIn("tool_run_count:", graph_item)
        self.assertIn("has_input_summary:", node_item)
        self.assertIn("has_output_summary:", node_item)
        self.assertIn("has_input_summary:", tool_item)
        self.assertIn("has_output_summary:", tool_item)
        self.assertIn("evidence_ref_count:", tool_item)

        for block in [graph_detail, graph_item, graph_list, node_item, node_list, tool_item, tool_list]:
            self.assertIn("additionalProperties: false", block)
            for forbidden in [
                "\n        metadata_json:",
                "\n        inputs_summary:",
                "\n        outputs_summary:",
                "\n        input_summary:",
                "\n        output_summary:",
                "\n        tool_input:",
                "\n        tool_output:",
                "\n        raw_input:",
                "\n        raw_output:",
                "\n        request_payload:",
                "\n        result_json:",
                "\n        error_json:",
                "\n        final_answer:",
                "\n        reasoning_content:",
                "\n        langsmith_api_key:",
            ]:
                self.assertNotIn(forbidden, block)

    def test_admin_write_response_contracts_expose_only_ids_counts_and_messages(self) -> None:
        text = ADMIN_CONTRACT.read_text(encoding="utf-8")
        revoke_tokens = _schema_block(text, "AdminUserRefreshTokenRevokeResponse")
        model_config = _schema_block(text, "AdminModelConfigUpdateResponse")
        notebook_mutation = _schema_block(text, "AdminNotebookMutationResponse")
        notebook_delete = _schema_block(text, "AdminNotebookDeleteResponse")
        notebook_generate = _schema_block(text, "AdminNotebookKnowledgeGenerateResponse")
        notebook_rebuild = _schema_block(text, "AdminNotebookRebuildResponse")
        question_import = _schema_block(text, "AdminQuestionImportResponse")
        question_retire = _schema_block(text, "AdminQuestionRetireResponse")
        mastery = _schema_block(text, "AdminMasteryReevaluationResponse")

        self.assertIn("required: [user_id, revoked_token_count]", revoke_tokens)
        self.assertIn("revoked_token_count:", revoke_tokens)
        self.assertIn("required: [current_model]", model_config)
        self.assertIn("model_switching_enabled:", model_config)
        self.assertIn("model_switching_status:", model_config)
        self.assertIn("required: [subject_id, name]", notebook_mutation)
        self.assertIn("required: [subject_id]", notebook_delete)
        self.assertIn("required: [subject_id, subject_name]", notebook_generate)
        self.assertIn("required: [subject_id, subject_name, rebuild_source]", notebook_rebuild)
        self.assertIn("chapters:", notebook_rebuild)
        self.assertIn("total_chunks:", notebook_rebuild)
        self.assertIn("chapter_titles:", notebook_rebuild)
        self.assertIn("required: [total, inserted, updated, skipped]", question_import)
        self.assertIn("inserted:", question_import)
        self.assertIn("updated:", question_import)
        self.assertIn("skipped:", question_import)
        self.assertIn("required: [question_id, retired]", question_retire)
        self.assertIn("required: [user_id, run_id]", mastery)
        self.assertIn("updated_count:", mastery)
        self.assertIn("snapshot_count:", mastery)
        self.assertIn("consumed_signal_count:", mastery)
        self.assertIn("warning_count:", mastery)

        for block in [
            revoke_tokens,
            model_config,
            notebook_mutation,
            notebook_delete,
            notebook_generate,
            notebook_rebuild,
            question_import,
            question_retire,
            mastery,
        ]:
            self.assertIn("additionalProperties: false", block)
            for forbidden in [
                "\n        password_hash:",
                "\n        refresh_token:",
                "\n        token_hash:",
                "\n        items:",
                "\n        stem:",
                "\n        question_text:",
                "\n        answer:",
                "\n        explanation:",
                "\n        request_payload:",
                "\n        result_json:",
                "\n        error_json:",
                "\n        raw_events:",
                "\n        reasoning_content:",
            ]:
                self.assertNotIn(forbidden, block)


if __name__ == "__main__":
    unittest.main()
