from __future__ import annotations

import ast
import re
import sys
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[1]
CONTRACTS = ROOT / "contracts"
JAVA_SERVICES = ROOT / "java-services"
JAVA_CONTRACTS = ROOT / "java-services" / "shared-contracts" / "src" / "main" / "java" / "com" / "learningassistant" / "contracts"
JAVA_GENERATED_CONTRACTS = JAVA_CONTRACTS / "generated" / "Contracts.java"
PYTHON_CONTRACTS = ROOT / "ai-worker" / "app" / "contracts.py"
TS_GENERATED_CONTRACTS = ROOT / "contracts" / "generated" / "typescript" / "contracts.d.ts"
TS_RUNTIME_CONTRACTS = ROOT / "contracts" / "generated" / "typescript" / "runtime.ts"
TS_RUNTIME_JS_CONTRACTS = ROOT / "contracts" / "generated" / "typescript" / "runtime.js"
PY_GENERATED_CONTRACTS = ROOT / "contracts" / "generated" / "python" / "contracts.py"
PY_GENERATED_RUNTIME_CONTRACTS = ROOT / "contracts" / "generated" / "python" / "runtime.py"
FASTAPI_PUBLIC_ROUTE_FILES = (
    "backend/app/interfaces/auth/router.py",
    "backend/app/interfaces/api/chat.py",
    "backend/app/interfaces/api/model_config.py",
    "backend/app/interfaces/api/practice.py",
    "backend/app/interfaces/api/subjects.py",
    "backend/app/interfaces/api/upload.py",
    "backend/app/interfaces/api/user_data.py",
)
JAVA_PUBLIC_CONTROLLER_FILES = (
    "identity-service/src/main/java/com/learningassistant/identity/interfaces/api/AuthController.java",
    "identity-service/src/main/java/com/learningassistant/identity/interfaces/api/UserProfileController.java",
    "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/ChatController.java",
    "knowledge-service/src/main/java/com/learningassistant/knowledge/interfaces/api/KnowledgeController.java",
    "practice-service/src/main/java/com/learningassistant/practice/interfaces/api/PracticeController.java",
    "mastery-service/src/main/java/com/learningassistant/mastery/interfaces/api/MasteryController.java",
    "settings-service/src/main/java/com/learningassistant/settings/interfaces/api/SettingsController.java",
)
JAVA_INTERNAL_CONTROLLER_FILES = (
    "identity-service/src/main/java/com/learningassistant/identity/interfaces/api/InternalIdentityController.java",
    "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/InternalConversationController.java",
    "knowledge-service/src/main/java/com/learningassistant/knowledge/interfaces/api/InternalKnowledgeController.java",
    "practice-service/src/main/java/com/learningassistant/practice/interfaces/api/InternalPracticeController.java",
    "mastery-service/src/main/java/com/learningassistant/mastery/interfaces/api/InternalMasteryController.java",
)


def load_yaml(path: Path) -> dict:
    with path.open("r", encoding="utf-8") as handle:
        payload = yaml.safe_load(handle)
    if not isinstance(payload, dict):
        raise AssertionError(f"{path} did not parse to a mapping")
    return payload


def camel_to_snake(value: str) -> str:
    return re.sub(r"(?<!^)(?=[A-Z])", "_", value).lower()


def split_java_record_components(source: str) -> list[str]:
    components: list[str] = []
    current: list[str] = []
    generic_depth = 0
    annotation_depth = 0
    for char in source:
        if char == "<" and annotation_depth == 0:
            generic_depth += 1
        elif char == ">" and annotation_depth == 0:
            generic_depth = max(0, generic_depth - 1)
        elif char == "(" and current and "".join(current).rstrip().endswith("@"):
            annotation_depth += 1
        elif char == "(" and annotation_depth > 0:
            annotation_depth += 1
        elif char == ")" and annotation_depth > 0:
            annotation_depth -= 1
        if char == "," and generic_depth == 0 and annotation_depth == 0:
            components.append("".join(current).strip())
            current = []
        else:
            current.append(char)
    if current:
        components.append("".join(current).strip())
    return components


def java_record_wire_fields(path: Path) -> set[str]:
    text = path.read_text(encoding="utf-8")
    match = re.search(r"public\s+record\s+\w+\s*\((?P<body>.*?)\)\s*\{", text, re.DOTALL)
    if not match:
        raise AssertionError(f"could not parse Java record fields: {path}")
    fields: set[str] = set()
    for component in split_java_record_components(match.group("body")):
        cleaned = re.sub(r"@\w+(?:\([^)]*\))?\s*", "", component)
        parts = cleaned.split()
        if not parts:
            continue
        fields.add(camel_to_snake(parts[-1]))
    return fields


def java_generated_string_constants(class_name: str) -> dict[str, str]:
    text = JAVA_GENERATED_CONTRACTS.read_text(encoding="utf-8")
    match = re.search(
        rf"public\s+static\s+final\s+class\s+{re.escape(class_name)}\s*\{{(?P<body>.*?)\n    \}}",
        text,
        re.DOTALL,
    )
    if not match:
        raise AssertionError(f"could not parse generated Java string constants: {class_name}")
    constants = dict(re.findall(r'public\s+static\s+final\s+String\s+([A-Z0-9_]+)\s*=\s*"([^"]+)";', match.group("body")))
    if not constants:
        raise AssertionError(f"generated Java string constants are empty: {class_name}")
    return constants


def java_enum_wire_values(path: Path) -> set[str]:
    text = path.read_text(encoding="utf-8")
    values = set(re.findall(r"\b[A-Z][A-Z0-9_]*\(\"([^\"]+)\"\)", text))
    for class_name, constant_name in re.findall(
        r"\b[A-Z][A-Z0-9_]*\(Contracts\.(AiTaskTypes|SourcePolicies|AiTaskResultStatuses|InternalAiJobResponseStatuses|ChatResponseStatuses|ChatJobResponseStatuses)\.([A-Z0-9_]+)\)",
        text,
    ):
        constants = java_generated_string_constants(class_name)
        if constant_name not in constants:
            raise AssertionError(f"{path} references unknown generated Java constant: {class_name}.{constant_name}")
        values.add(constants[constant_name])
    if not values:
        raise AssertionError(f"could not parse Java enum wire values: {path}")
    return values


def python_generated_string_constants(name: str) -> dict[str, str]:
    module = ast.parse(PY_GENERATED_RUNTIME_CONTRACTS.read_text(encoding="utf-8"))
    for node in module.body:
        if (
            isinstance(node, ast.Assign)
            and len(node.targets) == 1
            and isinstance(node.targets[0], ast.Name)
            and node.targets[0].id == name
            and isinstance(node.value, ast.Dict)
        ):
            constants: dict[str, str] = {}
            for key, value in zip(node.value.keys, node.value.values):
                if (
                    isinstance(key, ast.Constant)
                    and isinstance(key.value, str)
                    and isinstance(value, ast.Constant)
                    and isinstance(value.value, str)
                ):
                    constants[key.value] = value.value
            if not constants:
                raise AssertionError(f"generated Python string constants are empty: {name}")
            return constants
    raise AssertionError(f"could not parse generated Python string constants: {name}")


def python_generated_constant_value(name: str, constant_name: str, *, path: Path) -> str:
    constants = python_generated_string_constants(name)
    if constant_name not in constants:
        raise AssertionError(f"{path} references unknown generated Python constant: {name}.{constant_name}")
    return constants[constant_name]


def python_model_fields(class_name: str) -> set[str]:
    module = ast.parse(PYTHON_CONTRACTS.read_text(encoding="utf-8"))
    for node in module.body:
        if isinstance(node, ast.ClassDef) and node.name == class_name:
            return {
                statement.target.id
                for statement in node.body
                if isinstance(statement, ast.AnnAssign) and isinstance(statement.target, ast.Name)
            }
    raise AssertionError(f"could not parse Python model fields: {class_name}")


def python_enum_values(class_name: str) -> set[str]:
    module = ast.parse(PYTHON_CONTRACTS.read_text(encoding="utf-8"))
    for node in module.body:
        if isinstance(node, ast.ClassDef) and node.name == class_name:
            values = set()
            for statement in node.body:
                if (
                    isinstance(statement, ast.Assign)
                    and len(statement.targets) == 1
                    and isinstance(statement.targets[0], ast.Name)
                    and isinstance(statement.value, ast.Constant)
                    and isinstance(statement.value.value, str)
                ):
                    values.add(statement.value.value)
                elif (
                    isinstance(statement, ast.Assign)
                    and len(statement.targets) == 1
                    and isinstance(statement.targets[0], ast.Name)
                    and isinstance(statement.value, ast.Subscript)
                    and isinstance(statement.value.value, ast.Name)
                    and statement.value.value.id in {"AI_TASK_TYPES", "SOURCE_POLICIES", "AI_TASK_RESULT_STATUSES"}
                    and isinstance(statement.value.slice, ast.Constant)
                    and isinstance(statement.value.slice.value, str)
                ):
                    values.add(
                        python_generated_constant_value(
                            statement.value.value.id,
                            statement.value.slice.value,
                            path=PYTHON_CONTRACTS,
                        )
                    )
            if values:
                return values
    raise AssertionError(f"could not parse Python enum values: {class_name}")


def schema_properties(payload: dict, schema_name: str) -> set[str]:
    schemas = payload.get("components", {}).get("schemas", {})
    schema = schemas.get(schema_name)
    if not isinstance(schema, dict):
        raise AssertionError(f"missing schema: {schema_name}")
    properties = schema.get("properties")
    if not isinstance(properties, dict):
        raise AssertionError(f"schema has no properties: {schema_name}")
    return set(properties)


def schema_enum_values(payload: dict, schema_name: str, property_name: str) -> set[str]:
    schemas = payload.get("components", {}).get("schemas", {})
    schema = schemas.get(schema_name, {})
    properties = schema.get("properties", {})
    values = properties.get(property_name, {}).get("enum")
    if not isinstance(values, list):
        raise AssertionError(f"{schema_name}.{property_name} has no enum")
    return set(values)


def assert_same(label: str, expected: set[str], actual: set[str]) -> None:
    missing = sorted(expected.difference(actual))
    extra = sorted(actual.difference(expected))
    if missing or extra:
        raise AssertionError(f"{label} drift: missing={missing}, extra={extra}")


def public_operation_ids(payload: dict) -> set[str]:
    paths = payload.get("paths") or {}
    operation_ids: set[str] = set()
    for openapi_path, path_item in paths.items():
        if not isinstance(path_item, dict):
            raise AssertionError(f"public-api path did not parse to a mapping: {openapi_path}")
        for method, operation in path_item.items():
            if method == "parameters" or method.startswith("x-"):
                continue
            if not isinstance(operation, dict):
                continue
            operation_id = str(operation.get("operationId") or "").strip()
            if not operation_id:
                raise AssertionError(f"public-api operation missing operationId: {method.upper()} {openapi_path}")
            operation_ids.add(operation_id)
    if not operation_ids:
        raise AssertionError("public-api has no operationIds")
    return operation_ids


def public_openapi_method_paths(payload: dict) -> set[tuple[str, str]]:
    paths = payload.get("paths") or {}
    method_paths: set[tuple[str, str]] = set()
    for openapi_path, path_item in paths.items():
        if not isinstance(path_item, dict):
            raise AssertionError(f"public-api path did not parse to a mapping: {openapi_path}")
        for method, operation in path_item.items():
            if method == "parameters" or method.startswith("x-") or not isinstance(operation, dict):
                continue
            method_paths.add((method.upper(), str(openapi_path)))
    if not method_paths:
        raise AssertionError("public-api has no method/path operations")
    return method_paths


def openapi_method_paths(payload: dict, label: str) -> set[tuple[str, str]]:
    paths = payload.get("paths") or {}
    method_paths: set[tuple[str, str]] = set()
    for openapi_path, path_item in paths.items():
        if not isinstance(path_item, dict):
            raise AssertionError(f"{label} path did not parse to a mapping: {openapi_path}")
        for method, operation in path_item.items():
            if method == "parameters" or method.startswith("x-") or not isinstance(operation, dict):
                continue
            method_paths.add((method.upper(), str(openapi_path)))
    if not method_paths:
        raise AssertionError(f"{label} has no method/path operations")
    return method_paths


def openapi_method_paths_by_operation_id(payload: dict, label: str) -> dict[str, tuple[str, str]]:
    paths = payload.get("paths") or {}
    operations: dict[str, tuple[str, str]] = {}
    for openapi_path, path_item in paths.items():
        if not isinstance(path_item, dict):
            raise AssertionError(f"{label} path did not parse to a mapping: {openapi_path}")
        for method, operation in path_item.items():
            if method == "parameters" or method.startswith("x-") or not isinstance(operation, dict):
                continue
            operation_id = str(operation.get("operationId") or "").strip()
            if not operation_id:
                raise AssertionError(f"{label} operation missing operationId: {method.upper()} {openapi_path}")
            operations[operation_id] = (method.upper(), str(openapi_path))
    if not operations:
        raise AssertionError(f"{label} has no operationIds")
    return operations


def fastapi_public_method_paths() -> set[tuple[str, str]]:
    method_paths: set[tuple[str, str]] = set()
    http_methods = {"get", "post", "put", "delete", "patch"}
    for relative_path in FASTAPI_PUBLIC_ROUTE_FILES:
        source_path = ROOT / relative_path
        if not source_path.exists():
            raise AssertionError(f"missing FastAPI compatibility route source: {relative_path}")
        module = ast.parse(source_path.read_text(encoding="utf-8"))
        for node in ast.walk(module):
            if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                continue
            for decorator in node.decorator_list:
                if not isinstance(decorator, ast.Call):
                    continue
                func = decorator.func
                if (
                    not isinstance(func, ast.Attribute)
                    or func.attr not in http_methods
                    or not isinstance(func.value, ast.Name)
                    or func.value.id != "router"
                    or not decorator.args
                    or not isinstance(decorator.args[0], ast.Constant)
                    or not isinstance(decorator.args[0].value, str)
                ):
                    continue
                route_path = decorator.args[0].value.strip()
                if not route_path.startswith("/"):
                    raise AssertionError(f"{relative_path} has non-absolute public route: {route_path}")
                method_paths.add((func.attr.upper(), route_path))
    if not method_paths:
        raise AssertionError("could not parse any FastAPI public routes")
    return method_paths


def assert_fastapi_public_compatibility(public_api: dict) -> None:
    expected = fastapi_public_method_paths()
    actual = public_openapi_method_paths(public_api)
    missing = sorted(expected.difference(actual))
    if missing:
        formatted = [f"{method} {path}" for method, path in missing]
        raise AssertionError(f"public-api missing FastAPI compatibility routes: {formatted}")


def java_mapping_paths(annotation_args: str | None) -> list[str]:
    if annotation_args is None or not annotation_args.strip():
        return [""]
    paths = [
        match
        for match in re.findall(r'"([^"]*)"', annotation_args)
        if match == "" or match.startswith("/")
    ]
    return paths or [""]


def join_java_paths(base_path: str, method_path: str) -> str:
    base = (base_path or "").strip()
    method = (method_path or "").strip()
    if not base:
        full_path = method or "/"
    elif not method:
        full_path = base
    else:
        full_path = f"{base.rstrip('/')}/{method.lstrip('/')}"
    full_path = re.sub(r"/+", "/", full_path)
    if full_path == "/api":
        return "/"
    if full_path.startswith("/api/"):
        return full_path[len("/api"):]
    return full_path


def java_public_controller_method_paths() -> set[tuple[str, str]]:
    method_paths: set[tuple[str, str]] = set()
    method_by_annotation = {
        "GetMapping": "GET",
        "PostMapping": "POST",
        "PutMapping": "PUT",
        "DeleteMapping": "DELETE",
    }
    mapping_pattern = re.compile(
        r"@(GetMapping|PostMapping|PutMapping|DeleteMapping)(?:\((.*?)\))?",
        re.DOTALL,
    )
    for relative_path in JAVA_PUBLIC_CONTROLLER_FILES:
        source_path = JAVA_SERVICES / relative_path
        if not source_path.exists():
            raise AssertionError(f"missing Java public controller source: {relative_path}")
        source = source_path.read_text(encoding="utf-8")
        class_mapping = re.search(r"@RequestMapping\((.*?)\)\s*public\s+class\s+\w+", source, re.DOTALL)
        base_paths = java_mapping_paths(class_mapping.group(1) if class_mapping else None)
        for match in mapping_pattern.finditer(source):
            method = method_by_annotation[match.group(1)]
            for base_path in base_paths:
                for method_path in java_mapping_paths(match.group(2)):
                    full_path = join_java_paths(base_path, method_path)
                    if not full_path.startswith("/"):
                        raise AssertionError(f"{relative_path} has non-absolute public route: {full_path}")
                    method_paths.add((method, full_path))
    if not method_paths:
        raise AssertionError("could not parse any Java public controller routes")
    return method_paths


def java_internal_controller_method_paths() -> set[tuple[str, str]]:
    method_paths: set[tuple[str, str]] = set()
    method_by_annotation = {
        "GetMapping": "GET",
        "PostMapping": "POST",
        "PutMapping": "PUT",
        "DeleteMapping": "DELETE",
    }
    mapping_pattern = re.compile(
        r"@(GetMapping|PostMapping|PutMapping|DeleteMapping)(?:\((.*?)\))?",
        re.DOTALL,
    )
    for relative_path in JAVA_INTERNAL_CONTROLLER_FILES:
        source_path = JAVA_SERVICES / relative_path
        if not source_path.exists():
            raise AssertionError(f"missing Java internal controller source: {relative_path}")
        source = source_path.read_text(encoding="utf-8")
        class_mapping = re.search(r"@RequestMapping\((.*?)\)\s*public\s+class\s+\w+", source, re.DOTALL)
        base_paths = java_mapping_paths(class_mapping.group(1) if class_mapping else None)
        for match in mapping_pattern.finditer(source):
            method = method_by_annotation[match.group(1)]
            for base_path in base_paths:
                for method_path in java_mapping_paths(match.group(2)):
                    full_path = join_java_paths(base_path, method_path)
                    if not full_path.startswith("/internal/"):
                        raise AssertionError(f"{relative_path} has non-internal route: {full_path}")
                    method_paths.add((method, full_path))
    if not method_paths:
        raise AssertionError("could not parse any Java internal controller routes")
    return method_paths


def ai_worker_internal_method_paths(internal_api: dict) -> set[tuple[str, str]]:
    source_path = ROOT / "ai-worker" / "app" / "vector_search.py"
    if not source_path.exists():
        raise AssertionError("missing ai-worker internal HTTP source: ai-worker/app/vector_search.py")
    source = source_path.read_text(encoding="utf-8")
    operations_by_id = openapi_method_paths_by_operation_id(internal_api, "internal-api")
    operation_ids = set(re.findall(r'_contract_get_(?:path|route)\("([^"]+)"\)', source))
    if not operation_ids:
        raise AssertionError("ai-worker/app/vector_search.py has no generated internal route bindings")
    method_paths: set[tuple[str, str]] = set()
    for operation_id in operation_ids:
        if operation_id not in operations_by_id:
            raise AssertionError(f"ai-worker internal route references unknown internal operation: {operation_id}")
        method, path = operations_by_id[operation_id]
        if method != "GET":
            raise AssertionError(f"ai-worker internal route {operation_id} must be GET, got {method}")
        constant_name = {
            "getAiWorkerHealth": "AI_WORKER_HEALTH_PATH",
            "searchAiWorkerPgvector": "AI_WORKER_VECTOR_SEARCH_PATH",
        }.get(operation_id)
        if constant_name and constant_name not in source:
            raise AssertionError(f"ai-worker/app/vector_search.py missing route constant: {constant_name}")
        success_constant_name = {
            "getAiWorkerHealth": "AI_WORKER_HEALTH_SUCCESS_STATUS",
            "searchAiWorkerPgvector": "AI_WORKER_VECTOR_SEARCH_SUCCESS_STATUS",
        }.get(operation_id)
        if success_constant_name and success_constant_name not in source:
            raise AssertionError(
                f"ai-worker/app/vector_search.py missing route success-status constant: {success_constant_name}"
            )
        method_paths.add((method, path))
    return method_paths


def assert_java_public_controller_compatibility(public_api: dict) -> None:
    expected = public_openapi_method_paths(public_api)
    actual = java_public_controller_method_paths()
    missing = sorted(expected.difference(actual))
    extra = sorted(actual.difference(expected))
    if missing or extra:
        missing_formatted = [f"{method} {path}" for method, path in missing]
        extra_formatted = [f"{method} {path}" for method, path in extra]
        raise AssertionError(
            "Java public controllers must match public OpenAPI method/path surface: "
            f"missing={missing_formatted}, extra={extra_formatted}"
        )


def assert_internal_runtime_route_compatibility(internal_api: dict) -> None:
    expected = openapi_method_paths(internal_api, "internal-api")
    actual = java_internal_controller_method_paths() | ai_worker_internal_method_paths(internal_api)
    missing = sorted(expected.difference(actual))
    extra = sorted(actual.difference(expected))
    if missing or extra:
        missing_formatted = [f"{method} {path}" for method, path in missing]
        extra_formatted = [f"{method} {path}" for method, path in extra]
        raise AssertionError(
            "internal runtime routes must match internal OpenAPI method/path surface: "
            f"missing={missing_formatted}, extra={extra_formatted}"
        )


def assert_public_error_responses(payload: dict) -> None:
    components = payload.get("components", {})
    responses = components.get("responses", {}) if isinstance(components, dict) else {}
    error_response = responses.get("ErrorResponse") if isinstance(responses, dict) else None
    expected_ref = "#/components/schemas/ErrorResponse"
    if not isinstance(error_response, dict):
        raise AssertionError("public-api missing reusable components.responses.ErrorResponse")
    schema_ref = (
        error_response.get("content", {})
        .get("application/json", {})
        .get("schema", {})
        .get("$ref")
    )
    if schema_ref != expected_ref:
        raise AssertionError("components.responses.ErrorResponse must reference ErrorResponse schema")

    expected_response_ref = "#/components/responses/ErrorResponse"
    paths = payload.get("paths") or {}
    for openapi_path, path_item in paths.items():
        if not isinstance(path_item, dict):
            continue
        for method, operation in path_item.items():
            if method == "parameters" or method.startswith("x-") or not isinstance(operation, dict):
                continue
            responses_obj = operation.get("responses")
            operation_label = f"{method.upper()} {openapi_path}"
            if not isinstance(responses_obj, dict):
                raise AssertionError(f"{operation_label} missing responses")
            default_response = responses_obj.get("default")
            if default_response != {"$ref": expected_response_ref}:
                raise AssertionError(f"{operation_label} must declare default ErrorResponse")
            for status_code, response in responses_obj.items():
                status_text = str(status_code)
                if status_text.isdigit() and int(status_text) >= 400 and response != {"$ref": expected_response_ref}:
                    raise AssertionError(f"{operation_label} {status_text} must reference ErrorResponse")


def java_public_api_operation_constants() -> dict[str, str]:
    text = JAVA_GENERATED_CONTRACTS.read_text(encoding="utf-8")
    start = text.find("public static final class PublicApiOperations")
    end = text.find("public static final class InternalApiOperations")
    if start < 0 or end < 0 or end <= start:
        raise AssertionError(f"could not parse public API operations from {JAVA_GENERATED_CONTRACTS.relative_to(ROOT)}")
    public_text = text[start:end]
    constants = dict(re.findall(
        r"public\s+static\s+final\s+ApiOperation\s+([A-Z0-9_]+)\s*=\s*new\s+ApiOperation\(\"([^\"]+)\"",
        public_text,
    ))
    if not constants:
        raise AssertionError(f"could not parse public API operation constants from {JAVA_GENERATED_CONTRACTS.relative_to(ROOT)}")
    return constants


def assert_public_api(payload: dict) -> None:
    paths = payload.get("paths") or {}
    assert_fastapi_public_compatibility(payload)
    required_paths = {
        "/auth/register/send-code",
        "/auth/register/complete",
        "/auth/register",
        "/auth/login",
        "/auth/refresh",
        "/auth/logout",
        "/auth/change-password",
        "/auth/me",
        "/auth/wechat-mini/login",
        "/auth/wechat-mini/refresh",
        "/auth/wechat-mini/logout",
        "/chat",
        "/chat/sync",
        "/chat/jobs/{job_id}",
        "/chat/jobs/{job_id}/poll",
        "/subjects",
        "/subjects/{subject_id}",
        "/subjects/{subject_id}/knowledge/status",
        "/subjects/{subject_id}/generate",
        "/notebooks",
        "/notebooks/{subject_id}",
        "/notebooks/{subject_id}/knowledge/status",
        "/notebooks/{subject_id}/generate",
        "/upload",
        "/upload/urls",
        "/users/{user_id}/memory",
        "/users/{user_id}/knowledge/mastery",
        "/users/{user_id}/learning-center",
        "/users/{user_id}/profile",
        "/users/{user_id}/sessions",
        "/users/{user_id}/sessions/{session_id}",
        "/users/{user_id}/quiz/latest",
        "/users/{user_id}/practice/recommendations",
        "/practice/attempts",
        "/practice/packs",
        "/settings/model",
        "/settings/model/health",
        "/settings/observability/langsmith/health",
    }
    missing = sorted(required_paths.difference(paths))
    if missing:
        raise AssertionError(f"public-api missing paths: {missing}")
    schemas = payload.get("components", {}).get("schemas", {})
    for schema in (
        "ChatRequest",
        "ChatResponse",
        "ChatJobResponse",
        "ErrorResponse",
        "UserProfile",
        "UserProfileUpdateRequest",
        "ChatSession",
        "SessionMemory",
        "NotebookKnowledgeGenerationResponse",
        "LatestQuizResponse",
        "PracticeRecommendationsResponse",
        "QuizOption",
        "QuizItem",
        "PracticePackRequest",
        "QuizRecommendedOption",
        "QuizRequestResolution",
        "QuizClarificationPanel",
        "PracticeGenerationStatus",
        "PracticePackResponse",
        "PracticeAttemptRequest",
        "PracticeAttemptResponse",
        "MasteryScoreBreakdown",
        "MasteryEvaluationResult",
        "KnowledgeMasteryItem",
        "LearningCenterResponse",
        "LearningCenterSubject",
        "LearningCenterChapter",
        "LearningCenterTopic",
        "LearningCenterConcept",
        "LearningCenterNextMove",
        "LangSmithHealthResponse",
    ):
        if schema not in schemas:
            raise AssertionError(f"public-api missing schema: {schema}")
    chat_request = schemas["ChatRequest"]
    for field in ("user_id", "session_id", "question"):
        if field not in chat_request.get("required", []):
            raise AssertionError(f"ChatRequest does not require {field}")
    chat_response = schemas["ChatResponse"]
    for field in ("session_id", "question_type", "route", "final_answer", "explanation", "status"):
        if field not in chat_response.get("required", []):
            raise AssertionError(f"ChatResponse does not require {field}")
    if "retryable" not in chat_response.get("properties", {}):
        raise AssertionError("ChatResponse missing optional retryable failure metadata field")
    error_response = schemas["ErrorResponse"]
    error_properties = error_response.get("properties", {})
    for field in ("code", "detail", "error", "reason"):
        if field not in error_properties:
            raise AssertionError(f"ErrorResponse missing compatibility field: {field}")
    if "reason" not in error_response.get("required", []):
        raise AssertionError("ErrorResponse must require reason")
    assert_public_error_responses(payload)
    mastery_operation = paths["/users/{user_id}/knowledge/mastery"]["get"]
    mastery_query_parameters = {
        parameter.get("name")
        for parameter in mastery_operation.get("parameters", [])
        if isinstance(parameter, dict) and parameter.get("in") == "query"
    }
    for query_name in ("subject_id", "limit"):
        if query_name not in mastery_query_parameters:
            raise AssertionError(f"knowledgeMastery missing compatibility query parameter: {query_name}")
    practice_recommendations_operation = paths["/users/{user_id}/practice/recommendations"]["get"]
    practice_recommendations_query_parameters = {
        parameter.get("name")
        for parameter in practice_recommendations_operation.get("parameters", [])
        if isinstance(parameter, dict) and parameter.get("in") == "query"
    }
    for query_name in ("subject_id", "limit"):
        if query_name not in practice_recommendations_query_parameters:
            raise AssertionError(f"practiceRecommendations missing compatibility query parameter: {query_name}")
    model_health_operation = paths["/settings/model/health"]["get"]
    model_health_query_parameters = {
        parameter.get("name")
        for parameter in model_health_operation.get("parameters", [])
        if isinstance(parameter, dict) and parameter.get("in") == "query"
    }
    if "chat_model" not in model_health_query_parameters:
        raise AssertionError("modelHealth missing compatibility query parameter: chat_model")
    langsmith_health = schemas.get("LangSmithHealthResponse", {})
    langsmith_required = set(langsmith_health.get("required", []))
    for field in (
        "status",
        "enabled",
        "project",
        "endpoint",
        "has_api_key",
        "sdk_available",
        "client_ready",
        "langchain_tracing_v2",
        "langchain_project",
        "langchain_endpoint",
    ):
        if field not in langsmith_required:
            raise AssertionError(f"LangSmithHealthResponse must require {field}")
    expected_langsmith_statuses = {"disabled", "missing_api_key", "sdk_unavailable"}
    if schema_enum_values(payload, "LangSmithHealthResponse", "status") != expected_langsmith_statuses:
        raise AssertionError("LangSmithHealthResponse.status must enumerate redacted readiness states")
    if schema_enum_values(payload, "User", "status") != {"active"}:
        raise AssertionError("User.status must enumerate authenticated user states")
    expected_chat_question_types = {
        "application",
        "compare",
        "concept",
        "mastery_evaluation",
        "mcq_problem",
        "meta",
        "meta_tool_usage",
        "practice",
        "practice_generation",
        "problem",
        "realtime_or_fresh",
        "review",
        "simple_fact",
        "smalltalk",
    }
    if schema_enum_values(payload, "ChatResponse", "question_type") != expected_chat_question_types:
        raise AssertionError("ChatResponse.question_type must enumerate legacy and Java decision-boundary values")
    expected_chat_routes = {"agent", "direct", "explain", "fast", "limited", "mastery", "meta", "practice", "qa", "rag"}
    if schema_enum_values(payload, "ChatResponse", "route") != expected_chat_routes:
        raise AssertionError("ChatResponse.route must enumerate legacy and Java public route values")
    register_code = schemas.get("SendRegisterCodeResponse", {}).get("properties", {})
    for field in ("expires_in_seconds", "resend_after_seconds", "retry_after_seconds"):
        if field not in register_code:
            raise AssertionError(f"SendRegisterCodeResponse missing compatibility field: {field}")
    legacy_register = schemas.get("LegacyRegisterRequest", {})
    legacy_register_properties = legacy_register.get("properties", {})
    if "code" not in legacy_register_properties:
        raise AssertionError("LegacyRegisterRequest missing optional FastAPI-compatible code field")
    if "code" in legacy_register.get("required", []):
        raise AssertionError("LegacyRegisterRequest code must remain optional for no-code cutover fallback")
    wechat_logout = schemas.get("WechatMiniLogoutRequest", {})
    wechat_logout_properties = wechat_logout.get("properties", {})
    if "refresh_token" not in wechat_logout_properties:
        raise AssertionError("WechatMiniLogoutRequest missing optional refresh_token field")
    if "refresh_token" in wechat_logout.get("required", []):
        raise AssertionError("WechatMiniLogoutRequest refresh_token must remain optional for FastAPI compatibility")


def assert_internal_api(payload: dict) -> None:
    paths = payload.get("paths") or {}
    required_paths = {
        "/internal/identity/users/{user_id}",
        "/internal/knowledge/notebooks/{notebook_id}/retrieval-context",
        "/internal/knowledge/embedding/backlog",
        "/internal/knowledge/embedding/chunks/{chunk_id}/ready",
        "/internal/ai/vector-search",
        "/internal/ai/health",
        "/internal/conversation/sessions/{session_id}/trace",
        "/internal/conversation/mastery-evaluations",
        "/internal/mastery/events",
        "/internal/mastery/evaluation-triggers",
        "/internal/practice/packs",
        "/internal/practice/generated-packs",
    }
    missing = sorted(required_paths.difference(paths))
    if missing:
        raise AssertionError(f"internal-api missing paths: {missing}")
    schemas = payload.get("components", {}).get("schemas", {})
    if "GeneratedPracticePackRequest" not in schemas:
        raise AssertionError("internal-api missing schema: GeneratedPracticePackRequest")
    if "InternalPracticePackRequest" not in schemas:
        raise AssertionError("internal-api missing schema: InternalPracticePackRequest")
    if "InternalPracticePackResponse" not in schemas:
        raise AssertionError("internal-api missing schema: InternalPracticePackResponse")
    if "InternalQuizOption" not in schemas:
        raise AssertionError("internal-api missing schema: InternalQuizOption")
    if "InternalQuizItem" not in schemas:
        raise AssertionError("internal-api missing schema: InternalQuizItem")
    if "InternalQuizRecommendedOption" not in schemas:
        raise AssertionError("internal-api missing schema: InternalQuizRecommendedOption")
    if "InternalQuizRequestResolution" not in schemas:
        raise AssertionError("internal-api missing schema: InternalQuizRequestResolution")
    if "InternalQuizClarificationPanel" not in schemas:
        raise AssertionError("internal-api missing schema: InternalQuizClarificationPanel")
    if "InternalPracticeGenerationStatus" not in schemas:
        raise AssertionError("internal-api missing schema: InternalPracticeGenerationStatus")
    if "ConversationTraceResponse" not in schemas:
        raise AssertionError("internal-api missing schema: ConversationTraceResponse")
    trace_operation = paths["/internal/conversation/sessions/{session_id}/trace"]["get"]
    trace_parameters = {
        (parameter.get("name"), parameter.get("in")): parameter
        for parameter in trace_operation.get("parameters", [])
        if isinstance(parameter, dict)
    }
    user_parameter = trace_parameters.get(("user_id", "query"))
    if not user_parameter or user_parameter.get("required") is not True:
        raise AssertionError("internal conversation trace endpoint must require user_id query parameter")
    trace_schema = schemas.get("ConversationTraceResponse", {})
    trace_required = set(trace_schema.get("required", []))
    if "user_id" not in trace_required:
        raise AssertionError("ConversationTraceResponse must require user_id")
    if "AppendLearningEventsResponse" not in schemas:
        raise AssertionError("internal-api missing schema: AppendLearningEventsResponse")
    if "MasteryEvaluationTriggerResponse" not in schemas:
        raise AssertionError("internal-api missing schema: MasteryEvaluationTriggerResponse")
    if "AiWorkerHealth" not in schemas:
        raise AssertionError("internal-api missing schema: AiWorkerHealth")
    if schema_enum_values(payload, "AiWorkerHealth", "status") != {"ok", "degraded"}:
        raise AssertionError("AiWorkerHealth.status must enumerate internal readiness states")
    expected_learning_event_types = {
        "answer_repaired",
        "attempt_scored",
        "concept_explained",
        "evidence_used",
        "hint_requested",
        "insufficient_evidence",
        "mastery_updated",
        "misconception_detected",
        "next_step_recommended",
        "practice_attempt_submitted",
        "question_answered",
        "question_generated",
        "question_generation_degraded",
        "question_generation_failed",
        "question_reviewed",
        "stuck_reported",
        "tool_fallback_used",
    }
    if schema_enum_values(payload, "LearningEvent", "event_type") != expected_learning_event_types:
        raise AssertionError("LearningEvent.event_type must enumerate canonical learning event types")
    trigger_request = schemas.get("MasteryEvaluationTriggerRequest", {}).get("properties", {})
    if "max_events_per_batch" not in trigger_request:
        raise AssertionError("MasteryEvaluationTriggerRequest missing max_events_per_batch")


def assert_asyncapi(payload: dict) -> None:
    channels = payload.get("channels") or {}
    required_addresses = {
        "qaRequest": "learning.ai/qa.request",
        "practiceGenerateRequest": "learning.ai/practice.generate.request",
        "masteryEvaluateRequest": "learning.ai/mastery.evaluate.request",
        "qaResult": "learning.ai/qa.result",
        "practiceGenerateResult": "learning.ai/practice.generate.result",
        "masteryEvaluateResult": "learning.ai/mastery.evaluate.result",
    }
    missing = sorted(set(required_addresses).difference(channels))
    if missing:
        raise AssertionError(f"ai-tasks missing channels: {missing}")
    for channel_name, address in required_addresses.items():
        if channels.get(channel_name, {}).get("address") != address:
            raise AssertionError(
                f"ai-tasks {channel_name} must use address {address}, got {channels.get(channel_name, {}).get('address')}"
            )
    schemas = payload.get("components", {}).get("schemas", {})
    command = schemas.get("AiTaskCommand", {})
    result = schemas.get("AiTaskResult", {})
    for field in (
        "task_id",
        "request_id",
        "user_id",
        "session_id",
        "notebook_id",
        "task_type",
        "source_policy",
        "allow_web",
        "question",
        "payload",
        "deadline_ms",
        "trace_context",
    ):
        if field not in command.get("required", []):
            raise AssertionError(f"AiTaskCommand does not require {field}")
    if "chat_model" not in command.get("properties", {}):
        raise AssertionError("AiTaskCommand missing chat_model model-selection field")
    for field in ("task_id", "request_id", "user_id", "session_id", "notebook_id", "question"):
        property_schema = command.get("properties", {}).get(field, {})
        if property_schema.get("minLength") != 1:
            raise AssertionError(f"AiTaskCommand.{field} must declare minLength: 1")
    for field in (
        "task_id",
        "status",
        "final_response",
        "quiz_items",
        "learning_events",
        "tool_invocation_trace",
        "evidence_refs",
        "external_evidence_judgement",
        "metrics",
    ):
        if field not in result.get("required", []):
            raise AssertionError(f"AiTaskResult does not require {field}")
    if result.get("properties", {}).get("task_id", {}).get("minLength") != 1:
        raise AssertionError("AiTaskResult.task_id must declare minLength: 1")
    ai_quiz_item = schemas.get("AiQuizItem", {})
    ai_quiz_option = schemas.get("AiQuizOption", {})
    if not ai_quiz_item or not ai_quiz_option:
        raise AssertionError("ai-tasks must declare AiQuizItem and AiQuizOption schemas")
    quiz_items = result.get("properties", {}).get("quiz_items", {})
    if quiz_items.get("items", {}).get("$ref") != "#/components/schemas/AiQuizItem":
        raise AssertionError("AiTaskResult.quiz_items must reference AiQuizItem")
    if ai_quiz_item.get("properties", {}).get("options", {}).get("items", {}).get("$ref") != "#/components/schemas/AiQuizOption":
        raise AssertionError("AiQuizItem.options must reference AiQuizOption")
    if ai_quiz_item.get("additionalProperties") is not True or ai_quiz_option.get("additionalProperties") is not True:
        raise AssertionError("AiQuizItem/AiQuizOption must preserve additionalProperties for graph metadata")
    for field in ("question", "options", "correct_option"):
        if field not in ai_quiz_item.get("required", []):
            raise AssertionError(f"AiQuizItem does not require {field}")
    for field in ("key", "text"):
        if field not in ai_quiz_option.get("required", []):
            raise AssertionError(f"AiQuizOption does not require {field}")
    if schema_enum_values(payload, "AiQuizOption", "key") != {"A", "B", "C", "D"}:
        raise AssertionError("AiQuizOption.key must enumerate A/B/C/D")
    if schema_enum_values(payload, "AiQuizItem", "correct_option") != {"A", "B", "C", "D"}:
        raise AssertionError("AiQuizItem.correct_option must enumerate A/B/C/D")


def asyncapi_channels(payload: dict) -> dict[str, str]:
    channels = payload.get("channels") or {}
    if not isinstance(channels, dict) or not channels:
        raise AssertionError("ai-tasks has no channels")
    parsed: dict[str, str] = {}
    for channel_name, channel in channels.items():
        if not isinstance(channel, dict):
            raise AssertionError(f"ai-tasks channel did not parse to a mapping: {channel_name}")
        address = str(channel.get("address") or "").strip()
        if not address:
            raise AssertionError(f"ai-tasks channel missing address: {channel_name}")
        parsed[str(channel_name)] = address
    return parsed


def java_constant_name(value: str) -> str:
    return camel_to_snake(value).upper()


def routing_key_from_asyncapi_address(channel_name: str, address: str) -> str:
    prefix = "learning.ai/"
    if not address.startswith(prefix):
        raise AssertionError(f"ai-tasks {channel_name} address must start with {prefix}: {address}")
    routing_key = address[len(prefix):].strip()
    if not routing_key:
        raise AssertionError(f"ai-tasks {channel_name} address has no routing key suffix: {address}")
    return routing_key


def assert_file_contains(path: Path, marker: str) -> None:
    text = path.read_text(encoding="utf-8")
    if marker not in text:
        raise AssertionError(f"{path.relative_to(ROOT)} missing contract marker: {marker}")


def worker_uses_dynamic_ai_channel_inventory(path: Path) -> bool:
    text = path.read_text(encoding="utf-8")
    required_markers = (
        "AI_TASK_CHANNELS",
        "for request_channel in sorted(AI_TASK_CHANNELS)",
        'request_channel.endswith("Request")',
        "_result_channel_for(request_channel)",
        "ai_task_routing_key(request_channel)",
    )
    return all(marker in text for marker in required_markers)


def assert_ai_task_channel_runtime_inventory(asyncapi: dict) -> None:
    channels = asyncapi_channels(asyncapi)
    request_channels = {channel for channel in channels if channel.endswith("Request")}
    result_channels = {channel for channel in channels if channel.endswith("Result")}
    if not request_channels:
        raise AssertionError("ai-tasks has no request channels")
    if not result_channels:
        raise AssertionError("ai-tasks has no result channels")

    java_publisher = (
        JAVA_SERVICES
        / "conversation-service"
        / "src"
        / "main"
        / "java"
        / "com"
        / "learningassistant"
        / "conversation"
        / "infrastructure"
        / "messaging"
        / "RabbitAiTaskPublisher.java"
    )
    java_messaging = (
        JAVA_SERVICES
        / "conversation-service"
        / "src"
        / "main"
        / "java"
        / "com"
        / "learningassistant"
        / "conversation"
        / "infrastructure"
        / "messaging"
        / "AiMessagingConfiguration.java"
    )
    python_worker = ROOT / "ai-worker" / "app" / "worker.py"
    for path in (
        JAVA_GENERATED_CONTRACTS,
        PY_GENERATED_RUNTIME_CONTRACTS,
        TS_RUNTIME_CONTRACTS,
        java_publisher,
        java_messaging,
        python_worker,
    ):
        if not path.exists():
            raise AssertionError(f"missing AsyncAPI runtime inventory file: {path.relative_to(ROOT)}")

    for marker in (
        "EXPECTED_TASK_TYPE_BY_RESULT_KEY",
        "AI_TASK_TYPES",
        "_failed_result_for_route_mismatch",
        "ai_task_route_mismatch",
    ):
        assert_file_contains(python_worker, marker)

    for channel_name, address in channels.items():
        routing_key = routing_key_from_asyncapi_address(channel_name, address)
        java_constant = java_constant_name(channel_name)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final AiTaskChannel {java_constant} = new AiTaskChannel("{channel_name}", "{address}", "{routing_key}")',
        )
        assert_file_contains(JAVA_GENERATED_CONTRACTS, f'Map.entry("{channel_name}", {java_constant})')
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{channel_name}': {{'address': '{address}', 'routing_key': '{routing_key}'}}",
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{channel_name}: {{ address: "{address}", routingKey: "{routing_key}" }}',
        )
        if not worker_uses_dynamic_ai_channel_inventory(python_worker):
            assert_file_contains(python_worker, f'ai_task_routing_key("{channel_name}")')

    for channel_name in sorted(request_channels):
        assert_file_contains(
            java_publisher,
            f"Contracts.AiTaskChannels.{java_constant_name(channel_name)}.routingKey()",
        )
        assert_file_contains(
            java_messaging,
            f"Contracts.AiTaskChannels.{java_constant_name(channel_name)}.routingKey()",
        )
    for channel_name in sorted(result_channels):
        assert_file_contains(
            java_messaging,
            f"Contracts.AiTaskChannels.{java_constant_name(channel_name)}.routingKey()",
        )


def assert_java_ai_result_status_guard(asyncapi: dict) -> None:
    listener_path = (
        JAVA_SERVICES
        / "conversation-service"
        / "src"
        / "main"
        / "java"
        / "com"
        / "learningassistant"
        / "conversation"
        / "infrastructure"
        / "messaging"
        / "AiResultListener.java"
    )
    if not listener_path.exists():
        raise AssertionError(f"missing Java AI result listener: {listener_path.relative_to(ROOT)}")
    for status in sorted(schema_enum_values(asyncapi, "AiTaskResult", "status")):
        constant_name = java_constant_name(status)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{status}";',
        )
        assert_file_contains(
            listener_path,
            f"Contracts.AiTaskResultStatuses.{constant_name}.equals(result.status())",
        )
    assert_file_contains(JAVA_GENERATED_CONTRACTS, "public static final class AiTaskResultStatuses")
    assert_file_contains(JAVA_GENERATED_CONTRACTS, "public static final List<String> ALL")
    assert_file_contains(listener_path, "ai_result_contract_violation")
    assert_file_contains(listener_path, "ai_result_status_violation")


def assert_shared_dto_sync(public_api: dict, internal_api: dict, asyncapi: dict) -> None:
    public_java_records = {
        "ChatRequest": JAVA_CONTRACTS / "chat" / "ChatRequest.java",
        "ChatResponse": JAVA_CONTRACTS / "chat" / "ChatResponse.java",
        "ChatJobResponse": JAVA_CONTRACTS / "chat" / "ChatJobResponse.java",
    }
    for schema_name, java_path in public_java_records.items():
        assert_same(
            f"public-api {schema_name} properties vs Java shared-contracts",
            java_record_wire_fields(java_path),
            schema_properties(public_api, schema_name),
        )

    async_java_records = {
        "AiTaskCommand": JAVA_CONTRACTS / "ai" / "AiTaskCommand.java",
        "AiTaskResult": JAVA_CONTRACTS / "ai" / "AiTaskResult.java",
    }
    for schema_name, java_path in async_java_records.items():
        contract_fields = schema_properties(asyncapi, schema_name)
        assert_same(
            f"ai-tasks {schema_name} properties vs Java shared-contracts",
            java_record_wire_fields(java_path),
            contract_fields,
        )
        assert_same(
            f"ai-tasks {schema_name} properties vs Python ai-worker model",
            python_model_fields(schema_name),
            contract_fields,
        )

    assert_same(
        "AiTaskType enum Java vs AsyncAPI",
        java_enum_wire_values(JAVA_CONTRACTS / "ai" / "AiTaskType.java"),
        schema_enum_values(asyncapi, "AiTaskCommand", "task_type"),
    )
    assert_same(
        "AiTaskType enum Python vs AsyncAPI",
        python_enum_values("AiTaskType"),
        schema_enum_values(asyncapi, "AiTaskCommand", "task_type"),
    )
    assert_same(
        "SourcePolicy enum Java vs AsyncAPI",
        java_enum_wire_values(JAVA_CONTRACTS / "ai" / "SourcePolicy.java"),
        schema_enum_values(asyncapi, "AiTaskCommand", "source_policy"),
    )
    assert_same(
        "SourcePolicy enum Python vs AsyncAPI",
        python_enum_values("SourcePolicy"),
        schema_enum_values(asyncapi, "AiTaskCommand", "source_policy"),
    )
    ai_task_type_java = JAVA_CONTRACTS / "ai" / "AiTaskType.java"
    for value in sorted(schema_enum_values(asyncapi, "AiTaskCommand", "task_type")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(ai_task_type_java, f"Contracts.AiTaskTypes.{constant_name}")

    source_policy_java = JAVA_CONTRACTS / "ai" / "SourcePolicy.java"
    for value in sorted(schema_enum_values(asyncapi, "AiTaskCommand", "source_policy")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(source_policy_java, f"Contracts.SourcePolicies.{constant_name}")
    assert_file_contains(source_policy_java, "unsupported source_policy")

    assert_same(
        "AiTaskResultStatus enum Python vs AsyncAPI",
        python_enum_values("AiTaskResultStatus"),
        schema_enum_values(asyncapi, "AiTaskResult", "status"),
    )
    assert_same(
        "AiQuizOption properties vs public QuizOption",
        schema_properties(public_api, "QuizOption"),
        schema_properties(asyncapi, "AiQuizOption"),
    )
    assert_same(
        "AiQuizItem properties vs public QuizItem",
        schema_properties(public_api, "QuizItem"),
        schema_properties(asyncapi, "AiQuizItem"),
    )
    assert_same(
        "AiQuizOption key enum vs public QuizOption",
        schema_enum_values(public_api, "QuizOption", "key"),
        schema_enum_values(asyncapi, "AiQuizOption", "key"),
    )
    assert_same(
        "AiQuizItem correct_option enum vs public QuizItem",
        schema_enum_values(public_api, "QuizItem", "correct_option"),
        schema_enum_values(asyncapi, "AiQuizItem", "correct_option"),
    )

    chat_job_status_java = (
        JAVA_SERVICES
        / "conversation-service"
        / "src"
        / "main"
        / "java"
        / "com"
        / "learningassistant"
        / "conversation"
        / "domain"
        / "ChatJobStatus.java"
    )
    assert_same(
        "ChatJobStatus enum Java vs public-api ChatJobResponse status",
        java_enum_wire_values(chat_job_status_java),
        schema_enum_values(public_api, "ChatJobResponse", "status"),
    )
    for value in sorted(schema_enum_values(public_api, "ChatResponse", "status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    for schema_name, property_name, java_class_name, ts_constant_name, ts_type_name, py_constant_name in (
        (
            "ChatResponse",
            "question_type",
            "ChatResponseQuestionTypes",
            "CHAT_RESPONSE_QUESTION_TYPES",
            "ChatResponseQuestionTypeValue",
            "CHAT_RESPONSE_QUESTION_TYPES",
        ),
        (
            "ChatResponse",
            "route",
            "ChatResponseRoutes",
            "CHAT_RESPONSE_ROUTES",
            "ChatResponseRouteValue",
            "CHAT_RESPONSE_ROUTES",
        ),
    ):
        expected_values = schema_enum_values(public_api, schema_name, property_name)
        assert_same(
            f"{schema_name}.{property_name} enum Java generated constants",
            expected_values,
            set(java_generated_string_constants(java_class_name).values()),
        )
        assert_same(
            f"{schema_name}.{property_name} enum Python generated constants",
            expected_values,
            set(python_generated_string_constants(py_constant_name).values()),
        )
        assert_file_contains(TS_RUNTIME_CONTRACTS, f"export const {ts_constant_name}")
        assert_file_contains(TS_RUNTIME_CONTRACTS, f"export type {ts_type_name}")
        assert_file_contains(TS_RUNTIME_JS_CONTRACTS, f"exports.{ts_constant_name} = {ts_constant_name}")
        for value in sorted(expected_values):
            constant_name = java_constant_name(value)
            assert_file_contains(
                TS_RUNTIME_CONTRACTS,
                f'{constant_name}: "{value}"',
            )
    for value in sorted(schema_enum_values(public_api, "ChatJobResponse", "status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
        assert_file_contains(chat_job_status_java, f"Contracts.ChatJobResponseStatuses.{constant_name}")
    for value in sorted(schema_enum_values(public_api, "PracticeAttemptResponse", "analysis_status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    assert_same(
        "PracticeGenerationStatus status enum vs InternalPracticeGenerationStatus status enum",
        schema_enum_values(public_api, "PracticeGenerationStatus", "status"),
        schema_enum_values(internal_api, "InternalPracticeGenerationStatus", "status"),
    )
    for value in sorted(schema_enum_values(public_api, "PracticeGenerationStatus", "status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    quiz_option_keys = schema_enum_values(public_api, "QuizOption", "key")
    for label, values in (
        ("QuizItem.correct_option", schema_enum_values(public_api, "QuizItem", "correct_option")),
        ("PracticeAttemptRequest.selected_option", schema_enum_values(public_api, "PracticeAttemptRequest", "selected_option")),
        ("PracticeAttemptResponse.selected_option", schema_enum_values(public_api, "PracticeAttemptResponse", "selected_option")),
        ("PracticeAttemptResponse.correct_option", schema_enum_values(public_api, "PracticeAttemptResponse", "correct_option")),
        ("InternalQuizOption.key", schema_enum_values(internal_api, "InternalQuizOption", "key")),
        ("InternalQuizItem.correct_option", schema_enum_values(internal_api, "InternalQuizItem", "correct_option")),
    ):
        assert_same(f"QuizOption.key enum vs {label} enum", quiz_option_keys, values)
    assert_same(
        "QuizOption.key enum Java generated constants",
        quiz_option_keys,
        set(java_generated_string_constants("QuizOptionKeys").values()),
    )
    assert_same(
        "QuizOption.key enum Python generated constants",
        quiz_option_keys,
        set(python_generated_string_constants("QUIZ_OPTION_KEYS").values()),
    )
    assert_file_contains(TS_RUNTIME_CONTRACTS, "export const QUIZ_OPTION_KEYS")
    assert_file_contains(TS_RUNTIME_CONTRACTS, "export type QuizOptionKeyValue")
    assert_file_contains(TS_RUNTIME_JS_CONTRACTS, "exports.QUIZ_OPTION_KEYS = QUIZ_OPTION_KEYS")
    for value in sorted(quiz_option_keys):
        constant_name = java_constant_name(value)
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
    for schema_name, property_name, internal_schema_name, java_class_name, ts_constant_name, ts_type_name, py_constant_name in (
        (
            "User",
            "status",
            "InternalUser",
            "UserStatuses",
            "USER_STATUSES",
            "UserStatusValue",
            "USER_STATUSES",
        ),
        (
            "QuizRequestResolution",
            "action",
            "InternalQuizRequestResolution",
            "QuizRequestActions",
            "QUIZ_REQUEST_ACTIONS",
            "QuizRequestActionValue",
            "QUIZ_REQUEST_ACTIONS",
        ),
        (
            "QuizRequestResolution",
            "intent",
            "InternalQuizRequestResolution",
            "QuizRequestIntents",
            "QUIZ_REQUEST_INTENTS",
            "QuizRequestIntentValue",
            "QUIZ_REQUEST_INTENTS",
        ),
        (
            "QuizRequestResolution",
            "source",
            "InternalQuizRequestResolution",
            "QuizRequestSources",
            "QUIZ_REQUEST_SOURCES",
            "QuizRequestSourceValue",
            "QUIZ_REQUEST_SOURCES",
        ),
        (
            "QuizRequestResolution",
            "question_type",
            "InternalQuizRequestResolution",
            "QuizQuestionTypes",
            "QUIZ_QUESTION_TYPES",
            "QuizQuestionTypeValue",
            "QUIZ_QUESTION_TYPES",
        ),
        (
            "QuizRequestResolution",
            "difficulty",
            "InternalQuizRequestResolution",
            "QuizDifficulties",
            "QUIZ_DIFFICULTIES",
            "QuizDifficultyValue",
            "QUIZ_DIFFICULTIES",
        ),
        (
            "QuizRequestResolution",
            "target_module",
            "InternalQuizRequestResolution",
            "QuizTargetModules",
            "QUIZ_TARGET_MODULES",
            "QuizTargetModuleValue",
            "QUIZ_TARGET_MODULES",
        ),
    ):
        expected_values = schema_enum_values(public_api, schema_name, property_name)
        assert_same(
            f"{schema_name}.{property_name} enum vs {internal_schema_name}.{property_name} enum",
            expected_values,
            schema_enum_values(internal_api, internal_schema_name, property_name),
        )
        assert_same(
            f"{schema_name}.{property_name} enum Java generated constants",
            expected_values,
            set(java_generated_string_constants(java_class_name).values()),
        )
        assert_same(
            f"{schema_name}.{property_name} enum Python generated constants",
            expected_values,
            set(python_generated_string_constants(py_constant_name).values()),
        )
        assert_file_contains(TS_RUNTIME_CONTRACTS, f"export const {ts_constant_name}")
        assert_file_contains(TS_RUNTIME_CONTRACTS, f"export type {ts_type_name}")
        assert_file_contains(TS_RUNTIME_JS_CONTRACTS, f"exports.{ts_constant_name} = {ts_constant_name}")
        for value in sorted(expected_values):
            constant_name = java_constant_name(value)
            assert_file_contains(
                TS_RUNTIME_CONTRACTS,
                f'{constant_name}: "{value}"',
            )
    for value in sorted(schema_enum_values(public_api, "NotebookKnowledgeStatus", "coverage_level")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    assert_same(
        "ModelConfigResponse model_switching_status vs ModelHealthResponse model_switching_status",
        schema_enum_values(public_api, "ModelConfigResponse", "model_switching_status"),
        schema_enum_values(public_api, "ModelHealthResponse", "model_switching_status"),
    )
    for value in sorted(schema_enum_values(public_api, "ModelConfigResponse", "model_switching_status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    for value in sorted(schema_enum_values(public_api, "LangSmithHealthResponse", "status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    for value in sorted(schema_enum_values(public_api, "LearningCenterResponse", "facts_source")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    for value in sorted(schema_enum_values(public_api, "KnowledgeMasteryItem", "mastery_level")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    ai_worker_health_statuses = schema_enum_values(internal_api, "AiWorkerHealth", "status")
    assert_same(
        "AiWorkerHealth status enum Java generated constants",
        ai_worker_health_statuses,
        set(java_generated_string_constants("AiWorkerHealthStatuses").values()),
    )
    assert_same(
        "AiWorkerHealth status enum Python generated constants",
        ai_worker_health_statuses,
        set(python_generated_string_constants("AI_WORKER_HEALTH_STATUSES").values()),
    )
    assert_file_contains(TS_RUNTIME_CONTRACTS, "export const AI_WORKER_HEALTH_STATUSES")
    assert_file_contains(TS_RUNTIME_CONTRACTS, "export type AiWorkerHealthStatusValue")
    assert_file_contains(TS_RUNTIME_JS_CONTRACTS, "exports.AI_WORKER_HEALTH_STATUSES = AI_WORKER_HEALTH_STATUSES")
    for value in sorted(ai_worker_health_statuses):
        constant_name = java_constant_name(value)
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
    for schema_name, property_name, java_class_name, ts_constant_name, ts_type_name, py_constant_name in (
        (
            "LearningCenterConcept",
            "importance",
            "LearningCenterImportanceLevels",
            "LEARNING_CENTER_IMPORTANCE_LEVELS",
            "LearningCenterImportanceLevelValue",
            "LEARNING_CENTER_IMPORTANCE_LEVELS",
        ),
        (
            "LearningCenterConcept",
            "exam_frequency",
            "LearningCenterExamFrequencies",
            "LEARNING_CENTER_EXAM_FREQUENCIES",
            "LearningCenterExamFrequencyValue",
            "LEARNING_CENTER_EXAM_FREQUENCIES",
        ),
        (
            "LearningCenterConcept",
            "status",
            "LearningCenterStatuses",
            "LEARNING_CENTER_STATUSES",
            "LearningCenterStatusValue",
            "LEARNING_CENTER_STATUSES",
        ),
        (
            "LearningCenterConcept",
            "test_status",
            "LearningCenterTestStatuses",
            "LEARNING_CENTER_TEST_STATUSES",
            "LearningCenterTestStatusValue",
            "LEARNING_CENTER_TEST_STATUSES",
        ),
        (
            "LearningCenterNextMove",
            "action",
            "LearningCenterNextMoveActions",
            "LEARNING_CENTER_NEXT_MOVE_ACTIONS",
            "LearningCenterNextMoveActionValue",
            "LEARNING_CENTER_NEXT_MOVE_ACTIONS",
        ),
        (
            "LearningCenterNextMove",
            "status",
            "LearningCenterNextMoveStatuses",
            "LEARNING_CENTER_NEXT_MOVE_STATUSES",
            "LearningCenterNextMoveStatusValue",
            "LEARNING_CENTER_NEXT_MOVE_STATUSES",
        ),
        (
            "LearningCenterNextMove",
            "recommended_action",
            "LearningCenterNextMoveRecommendedActions",
            "LEARNING_CENTER_NEXT_MOVE_RECOMMENDED_ACTIONS",
            "LearningCenterNextMoveRecommendedActionValue",
            "LEARNING_CENTER_NEXT_MOVE_RECOMMENDED_ACTIONS",
        ),
    ):
        expected_values = schema_enum_values(public_api, schema_name, property_name)
        assert_same(
            f"{schema_name}.{property_name} enum Java generated constants",
            expected_values,
            set(java_generated_string_constants(java_class_name).values()),
        )
        assert_same(
            f"{schema_name}.{property_name} enum Python generated constants",
            expected_values,
            set(python_generated_string_constants(py_constant_name).values()),
        )
        assert_file_contains(TS_RUNTIME_CONTRACTS, f"export const {ts_constant_name}")
        assert_file_contains(TS_RUNTIME_CONTRACTS, f"export type {ts_type_name}")
        assert_file_contains(TS_RUNTIME_JS_CONTRACTS, f"exports.{ts_constant_name} = {ts_constant_name}")
        for value in sorted(expected_values):
            constant_name = java_constant_name(value)
            assert_file_contains(
                TS_RUNTIME_CONTRACTS,
                f'{constant_name}: "{value}"',
            )
    assert_same(
        "LearningCenterNextMove.status enum vs LearningCenterConcept.status enum",
        schema_enum_values(public_api, "LearningCenterConcept", "status"),
        schema_enum_values(public_api, "LearningCenterNextMove", "status"),
    )
    assert_same(
        "LearningCenterNextMove.action enum vs recommended_action enum",
        schema_enum_values(public_api, "LearningCenterNextMove", "action"),
        schema_enum_values(public_api, "LearningCenterNextMove", "recommended_action"),
    )
    for value in sorted(schema_enum_values(internal_api, "EmbeddingChunk", "embedding_status")):
        constant_name = java_constant_name(value)
        assert_file_contains(
            JAVA_GENERATED_CONTRACTS,
            f'public static final String {constant_name} = "{value}";',
        )
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )
        assert_file_contains(
            PY_GENERATED_RUNTIME_CONTRACTS,
            f"'{constant_name}': '{value}'",
        )
    learning_event_types = schema_enum_values(internal_api, "LearningEvent", "event_type")
    assert_same(
        "LearningEvent.event_type enum Java generated constants",
        learning_event_types,
        set(java_generated_string_constants("LearningEventTypes").values()),
    )
    assert_same(
        "LearningEvent.event_type enum Python generated constants",
        learning_event_types,
        set(python_generated_string_constants("LEARNING_EVENT_TYPES").values()),
    )
    assert_file_contains(TS_RUNTIME_CONTRACTS, "export const LEARNING_EVENT_TYPES")
    assert_file_contains(TS_RUNTIME_CONTRACTS, "export type LearningEventTypeValue")
    assert_file_contains(TS_RUNTIME_JS_CONTRACTS, "exports.LEARNING_EVENT_TYPES = LEARNING_EVENT_TYPES")
    for value in sorted(learning_event_types):
        constant_name = java_constant_name(value)
        assert_file_contains(
            TS_RUNTIME_CONTRACTS,
            f'{constant_name}: "{value}"',
        )


def assert_gateway_covers_public_api(public_api: dict) -> None:
    test_path = (
        JAVA_SERVICES
        / "gateway-service"
        / "src"
        / "test"
        / "java"
        / "com"
        / "learningassistant"
        / "gateway"
        / "interfaces"
        / "api"
        / "GatewayProxyControllerTest.java"
    )
    if not test_path.exists():
        raise AssertionError(f"missing gateway route matrix test: {test_path.relative_to(ROOT)}")
    test_text = test_path.read_text(encoding="utf-8")
    route_constants = set(re.findall(
        r"routeCase\(\s*Contracts\.PublicApiOperations\.([A-Z0-9_]+)",
        test_text,
    ))
    if not route_constants:
        raise AssertionError(f"{test_path.relative_to(ROOT)} has no generated public API route cases")
    operation_constants = java_public_api_operation_constants()
    unknown_constants = sorted(route_constants.difference(operation_constants))
    if unknown_constants:
        raise AssertionError(f"gateway route matrix references unknown public operations: {unknown_constants}")
    covered_operation_ids = {operation_constants[name] for name in route_constants}
    assert_same(
        "gateway route matrix vs public OpenAPI operationIds",
        public_operation_ids(public_api),
        covered_operation_ids,
    )
    if "Contracts.PublicApiOperations.ALL.stream()" not in test_text:
        raise AssertionError(f"{test_path.relative_to(ROOT)} must assert against Contracts.PublicApiOperations.ALL.stream()")


def assert_java_file_markers(relative_path: str, *markers: str) -> None:
    path = JAVA_SERVICES / relative_path
    if not path.exists():
        raise AssertionError(f"missing Java public surface file: {path.relative_to(ROOT)}")
    text = path.read_text(encoding="utf-8")
    for marker in markers:
        if marker not in text:
            raise AssertionError(f"{path.relative_to(ROOT)} missing public route marker: {marker}")


def assert_repository_file_markers(relative_path: str, *markers: str) -> None:
    path = ROOT / relative_path
    if not path.exists():
        raise AssertionError(f"missing refactor surface file: {path.relative_to(ROOT)}")
    text = path.read_text(encoding="utf-8")
    for marker in markers:
        if marker not in text:
            raise AssertionError(f"{path.relative_to(ROOT)} missing contract marker: {marker}")


def assert_java_public_service_surface() -> None:
    auth = "identity-service/src/main/java/com/learningassistant/identity/interfaces/api/AuthController.java"
    chat = "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/ChatController.java"
    knowledge = "knowledge-service/src/main/java/com/learningassistant/knowledge/interfaces/api/KnowledgeController.java"
    mastery = "mastery-service/src/main/java/com/learningassistant/mastery/interfaces/api/MasteryController.java"
    practice = "practice-service/src/main/java/com/learningassistant/practice/interfaces/api/PracticeController.java"
    profile = "identity-service/src/main/java/com/learningassistant/identity/interfaces/api/UserProfileController.java"
    settings = "settings-service/src/main/java/com/learningassistant/settings/interfaces/api/SettingsController.java"

    assert_java_file_markers(
        auth,
        '@RequestMapping("/api/auth")',
        '@PostMapping("/register/send-code")',
        '@PostMapping("/register/complete")',
        '@PostMapping("/register")',
        '@PostMapping("/login")',
        '@PostMapping("/refresh")',
        '@PostMapping("/logout")',
        '@PostMapping("/change-password")',
        '@GetMapping("/me")',
        '@PostMapping("/wechat-mini/login")',
        '@PostMapping("/wechat-mini/refresh")',
        '@PostMapping("/wechat-mini/logout")',
        "WechatMiniLogoutRequest",
        "request.code()",
        "authApplicationService.completeRegistration(",
        "authApplicationService.registerWithoutCode(",
    )
    assert_java_file_markers(
        "identity-service/src/main/java/com/learningassistant/identity/application/AuthApplicationService.java",
        "registerCodeCooldownRemainingSeconds(",
        "Duration.between(now, resendAt)",
        "registerCodeCooldownSeconds()",
    )
    assert_java_file_markers(
        "identity-service/src/test/java/com/learningassistant/identity/application/AuthApplicationServiceTest.java",
        "sendRegisterCodeDoesNotCreateAnotherChallengeDuringCooldown",
        "resendAfterSeconds()).isBetween(1, 59)",
        "challengeCountForEmail",
    )
    assert_java_file_markers(
        chat,
        'path = "/chat"',
        '@PostMapping("/chat/sync")',
        '@GetMapping("/chat/jobs/{job_id}")',
        '@PostMapping("/chat/jobs/{job_id}/poll")',
        '@GetMapping("/users/{user_id}/sessions")',
        '@DeleteMapping("/users/{user_id}/sessions/{session_id}")',
        "Contracts.ChatRequest",
        "Contracts.ChatResponse",
        "Contracts.ChatJobResponse",
        "Contracts.ChatSession",
        "Contracts.MessageResponse",
        "Contracts.ChatResponseStatuses.FAILED",
        'answerDeltaEvent.put("streaming_mode", syntheticAnswerDeltaMode(response))',
        'answerDeltaEvent.put("is_synthetic_delta", true)',
        'explanationEvent.put("retry_after_ms", response.retryAfterMs())',
        'event.put("retry_after_ms", response.retryAfterMs())',
        'explanationEvent.put("execution_mode", response.executionMode())',
        '"tool_invocation_trace",',
        "response.retryable()",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/ConversationContractMapper.java",
        "DeleteSessionResult",
        "sessionMemory(view.sessionMemory())",
        "new Contracts.SessionMemory(",
        "new Contracts.MessageResponse(result == null ? \"\" : result.message())",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/interfaces/api/ChatControllerContractTest.java",
        "sessionsAndDeleteUseGeneratedContracts",
        'mapValue(firstSession.get("session_memory"))',
        'containsEntry("summary_text", "复习栈的基本性质")',
        'containsEntry("last_question_type", "concept")',
        'doesNotContainKey("weak_points")',
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/ApiExceptionHandler.java",
        "Contracts.ErrorResponse",
        "ResponseEntity<ErrorResponse>",
        "new ErrorResponse(",
    )
    for service_name in (
        "identity-service",
        "knowledge-service",
        "practice-service",
        "mastery-service",
        "settings-service",
    ):
        assert_java_file_markers(
            f"{service_name}/src/main/java/com/learningassistant/{service_name.removesuffix('-service').replace('-', '')}/interfaces/api/ApiExceptionHandler.java",
            "Contracts.ErrorResponse",
            "ResponseEntity<ErrorResponse>",
            "new ErrorResponse(",
            "contentType(MediaType.APPLICATION_JSON)",
        )
        assert_java_file_markers(
            f"{service_name}/src/test/java/com/learningassistant/{service_name.removesuffix('-service').replace('-', '')}/interfaces/api/ApiExceptionHandlerTest.java",
            "ErrorResponse",
            "MediaType.APPLICATION_JSON",
            'containsEntry("code"',
            'containsEntry("reason"',
            'containsEntry("detail"',
            'containsEntry("error"',
        )
    assert_java_file_markers(
        knowledge,
        '"/subjects"',
        '"/notebooks"',
        '"/subjects/{subject_id}"',
        '"/notebooks/{subject_id}"',
        '"/subjects/{subject_id}/knowledge/status"',
        '"/notebooks/{subject_id}/knowledge/status"',
        '"/subjects/{subject_id}/generate"',
        '"/notebooks/{subject_id}/generate"',
        'value = "/upload"',
        '@PostMapping("/upload/urls")',
    )
    assert_java_file_markers(
        "knowledge-service/src/test/java/com/learningassistant/knowledge/interfaces/api/KnowledgeControllerContractTest.java",
        "publicKnowledgeRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.LIST_NOTEBOOKS",
        "Contracts.PublicApiOperations.LIST_SUBJECTS",
        "Contracts.PublicApiOperations.CREATE_NOTEBOOK",
        "Contracts.PublicApiOperations.CREATE_SUBJECT",
        "Contracts.PublicApiOperations.GET_NOTEBOOK",
        "Contracts.PublicApiOperations.GET_SUBJECT",
        "Contracts.PublicApiOperations.UPDATE_NOTEBOOK",
        "Contracts.PublicApiOperations.UPDATE_SUBJECT",
        "Contracts.PublicApiOperations.DELETE_NOTEBOOK",
        "Contracts.PublicApiOperations.DELETE_SUBJECT",
        "Contracts.PublicApiOperations.NOTEBOOK_KNOWLEDGE_STATUS",
        "Contracts.PublicApiOperations.SUBJECT_KNOWLEDGE_STATUS",
        "Contracts.PublicApiOperations.GENERATE_NOTEBOOK_KNOWLEDGE_BASE",
        "Contracts.PublicApiOperations.GENERATE_SUBJECT_KNOWLEDGE_BASE",
        "Contracts.PublicApiOperations.UPLOAD_PDF",
        "Contracts.PublicApiOperations.UPLOAD_URLS",
        "MediaType.MULTIPART_FORM_DATA_VALUE",
        "assertResponseStatus",
        "listNotebookUsesGeneratedResponseContract",
        "getNotebookUsesGeneratedResponseContract",
        "updateNotebookUsesGeneratedRequestAndResponseContract",
        "deleteNotebookReturnsGeneratedMessageResponseContract",
        "KnowledgeApplicationService.DeleteNotebookResult",
        "notebookAndLegacySubjectRoutesStayOnSameHandlers",
        "Contracts.NotebookKnowledgeCoverageLevels.READY",
        'containsExactlyInAnyOrder("/subjects", "/notebooks")',
        'containsExactlyInAnyOrder("/subjects/{subject_id}", "/notebooks/{subject_id}")',
    )
    assert_java_file_markers(
        "knowledge-service/src/test/java/com/learningassistant/knowledge/interfaces/api/InternalKnowledgeControllerTest.java",
        "internalKnowledgeRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT",
        "Contracts.InternalApiOperations.LIST_KNOWLEDGE_EMBEDDING_BACKLOG",
        "Contracts.InternalApiOperations.MARK_KNOWLEDGE_EMBEDDING_READY",
        "InternalKnowledgeController.class.getAnnotation(RequestMapping.class)",
        "prefixedMethodPath",
        "assertPathVariableNames",
        "assertRequestParamNames",
        "Contracts.EmbeddingChunkStatuses.PENDING",
        "Contracts.EmbeddingChunkStatuses.READY",
    )
    assert_java_file_markers(
        "knowledge-service/src/test/java/com/learningassistant/knowledge/application/KnowledgeApplicationServiceTest.java",
        "Contracts.EmbeddingChunkStatuses.PENDING",
        "Contracts.EmbeddingChunkStatuses.READY",
    )
    assert_java_file_markers(
        "knowledge-service/src/main/java/com/learningassistant/knowledge/application/KnowledgeApplicationService.java",
        "KnowledgeRetrievalProperties",
        "localTextFallbackEnabled()",
        "isPgvectorRuntimeChunk",
        "Contracts.EmbeddingChunkStatuses.PENDING",
        "Contracts.NotebookKnowledgeCoverageLevels.EMPTY",
        "Contracts.NotebookKnowledgeCoverageLevels.SPARSE",
        "Contracts.NotebookKnowledgeCoverageLevels.PARTIAL",
        "Contracts.NotebookKnowledgeCoverageLevels.READY",
        '"fallback_disabled"',
    )
    assert_java_file_markers(
        "knowledge-service/src/main/java/com/learningassistant/knowledge/domain/KnowledgeChunk.java",
        "Contracts.EmbeddingChunkStatuses.PENDING",
    )
    assert_java_file_markers(
        "knowledge-service/src/main/java/com/learningassistant/knowledge/infrastructure/persistence/JpaKnowledgeChunkEntity.java",
        "Contracts.EmbeddingChunkStatuses.PENDING",
        "Contracts.EmbeddingChunkStatuses.READY",
    )
    assert_java_file_markers(
        "knowledge-service/src/main/java/com/learningassistant/knowledge/infrastructure/persistence/JpaKnowledgeChunkRepositoryAdapter.java",
        "Contracts.EmbeddingChunkStatuses.READY",
    )
    assert_repository_file_markers(
        "java-services/knowledge-service/src/main/resources/application.yml",
        "local-text-fallback-enabled",
        "KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED:false",
    )
    assert_repository_file_markers(
        "docker-compose.java.yml",
        "RABBITMQ_DEFAULT_USER: ${RABBITMQ_USER:-guest}",
        "RABBITMQ_DEFAULT_PASS: ${RABBITMQ_PASSWORD:-guest}",
        "AI_WORKER_VECTOR_SEARCH_TIMEOUT_MS: ${AI_WORKER_VECTOR_SEARCH_TIMEOUT_MS:-1200}",
        "KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED: ${KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED:-false}",
        "KNOWLEDGE_EMBEDDING_REBUILD_ENABLED: ${KNOWLEDGE_EMBEDDING_REBUILD_ENABLED:-true}",
        "KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS: ${KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS:-30}",
        "KNOWLEDGE_EMBEDDING_REBUILD_LIMIT: ${KNOWLEDGE_EMBEDDING_REBUILD_LIMIT:-100}",
        "CHAT_SYNC_INLINE_BUDGET_SECONDS: ${CHAT_SYNC_INLINE_BUDGET_SECONDS:-5}",
        "CHAT_SYNC_POLL_RETRY_AFTER_MS: ${CHAT_SYNC_POLL_RETRY_AFTER_MS:-2000}",
        "CHAT_SYNC_JOB_TTL_SECONDS: ${CHAT_SYNC_JOB_TTL_SECONDS:-3600}",
        "CHAT_AI_TASK_DEADLINE_SECONDS: ${CHAT_AI_TASK_DEADLINE_SECONDS:-120}",
    )
    assert_repository_file_markers(
        ".env.example",
        "RABBITMQ_USER=learning_ai",
        "RABBITMQ_PASSWORD=replace-with-a-strong-rabbitmq-password",
        "AI_WORKER_VECTOR_SEARCH_TIMEOUT_MS=1200",
        "KNOWLEDGE_RETRIEVAL_LOCAL_TEXT_FALLBACK_ENABLED=false",
        "KNOWLEDGE_EMBEDDING_REBUILD_ENABLED=true",
        "KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS=30",
        "KNOWLEDGE_EMBEDDING_REBUILD_LIMIT=100",
        "CHAT_SYNC_INLINE_BUDGET_SECONDS=5",
        "CHAT_SYNC_POLL_RETRY_AFTER_MS=2000",
        "CHAT_SYNC_JOB_TTL_SECONDS=3600",
        "CHAT_AI_TASK_DEADLINE_SECONDS=120",
    )
    assert_java_file_markers(
        mastery,
        '@GetMapping("/users/{user_id}/memory")',
        '@GetMapping("/users/{user_id}/knowledge/mastery")',
        '@GetMapping("/users/{user_id}/learning-center")',
    )
    assert_java_file_markers(
        "mastery-service/src/main/java/com/learningassistant/mastery/interfaces/api/InternalMasteryController.java",
        '@PostMapping("/events")',
        '@PostMapping("/evaluation-triggers")',
        "mastery.evaluation-trigger.batch-size",
        "mastery.evaluation-trigger.max-events-per-batch",
        "defaultTriggerBatchSize",
        "defaultMaxEventsPerBatch",
    )
    assert_java_file_markers(
        practice,
        '@GetMapping("/users/{user_id}/practice/recommendations")',
        '@GetMapping("/users/{user_id}/quiz/latest")',
        'RequestParam(name = "subject_id", required = false) String subjectId',
        '@PostMapping("/practice/packs")',
        '@PostMapping("/practice/attempts")',
    )
    assert_java_file_markers(
        "practice-service/src/main/java/com/learningassistant/practice/application/PracticeApplicationService.java",
        "publishPracticeAttemptNonBlocking",
        "requestMasteryEvaluationNonBlocking",
        "practice learning event side effect failed",
        "practice mastery evaluation side effect failed",
        '"current_practice_question"',
        '"last_practice_pack"',
        '"context"',
        '"notebook_id"',
        "findLatestByUserIdAndSubjectId",
        "new LatestQuizBundle(\"\", normalizedSubjectId, List.of())",
        "firstNonBlank",
        "copyListOfMaps",
        "normalizeOptions",
        "requireCorrectOptionInOptions",
        "requireCompleteGeneratedOptions",
        "normalizeGeneratedQuizRequest",
        "normalizeQuizRequestEnum",
        "normalizeGenerationStatus",
        "normalizeGenerationStatusMapField",
        "normalizePracticeGenerationStatus",
        '"tool_invocation_trace"',
        '"metrics"',
        "options.key",
        "correct_option 必须匹配 options.key",
        "options 必须完整且唯一包含 A/B/C/D",
        "options.text 不能为空",
        "generation_status.status",
        "quiz_request.action",
        "Contracts.QuizOptionKeys.ALL",
        "Contracts.QuizOptionKeys.A",
        "Contracts.PracticeAttemptAnalysisStatuses.QUEUED",
        "Contracts.PracticeAttemptAnalysisStatuses.DUPLICATE",
        "Contracts.PracticeGenerationStatuses.COMPLETED",
        "Contracts.PracticeGenerationStatuses.ALL",
        "Contracts.QuizRequestActions.GENERATE_PRACTICE_PACK",
        "Contracts.QuizRequestActions.ALL",
        "Contracts.QuizRequestIntents.QUIZ_GENERATION",
        "Contracts.QuizRequestIntents.ALL",
        "Contracts.QuizRequestSources.EXPLICIT_USER_INPUT",
        "Contracts.QuizRequestSources.ALL",
        "Contracts.QuizQuestionTypes.SINGLE_CHOICE",
        "Contracts.QuizQuestionTypes.ALL",
        "Contracts.QuizDifficulties.ADAPTIVE",
        "Contracts.QuizDifficulties.ALL",
        "Contracts.QuizTargetModules.PRACTICE",
        "Contracts.QuizTargetModules.ALL",
    )
    assert_java_file_markers(
        "practice-service/src/main/java/com/learningassistant/practice/interfaces/api/InternalPracticeController.java",
        '@PostMapping("/packs")',
        '@PostMapping("/generated-packs")',
        "InternalPracticePackRequest",
        "InternalPracticePackResponse",
        "GeneratedPracticePackRequest",
        "PracticeContractMapper.generationStatusPayload(request.generationStatus())",
    )
    assert_java_file_markers(
        "practice-service/src/main/java/com/learningassistant/practice/interfaces/api/PracticeContractMapper.java",
        "PracticeGenerationStatus",
        "InternalPracticeGenerationStatus",
        "practiceGenerationStatus(result.generationStatus())",
        "internalPracticeGenerationStatus(result.generationStatus())",
        "quizItemPayload(QuizItem value)",
        "quizItemsPayload(List<QuizItem> values)",
        "internalQuizItemPayload(InternalQuizItem value)",
        "internalQuizItemsPayload(List<InternalQuizItem> values)",
        "internalQuizRequestPayload(InternalQuizRequestResolution value)",
        "OBJECT_MAPPER.convertValue(item, QuizItem.class)",
        "OBJECT_MAPPER.convertValue(item, InternalQuizItem.class)",
        "quizRequest(result.quizRequest())",
        "internalQuizRequest(result.quizRequest())",
        "generationStatusPayload(InternalPracticeGenerationStatus value)",
        "PRACTICE_GENERATION_STATUS_KEYS",
        "payload.putAll(value.additionalProperties())",
        "copyAdditionalProperties(status, payload, PRACTICE_GENERATION_STATUS_KEYS)",
        "target.putAdditionalProperty(key, value)",
        "new PracticeGenerationStatus(",
        "new InternalPracticeGenerationStatus(",
        "Contracts.PracticeGenerationStatuses.ALL.contains(status)",
        "masteryEvaluation(result.masteryEvaluation())",
        "new MasteryEvaluationResult(",
        "new MasteryScoreBreakdown(",
        "sessionMemory(result.sessionMemory())",
        "new SessionMemory(",
        "MASTERY_EVALUATION_REQUIRED_KEYS",
        "MASTERY_EVALUATION_ANSWER_TYPES",
        "MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS",
        "Contracts.KnowledgeMasteryLevels.ALL.contains(masteryLevel)",
        "validScoreBreakdown(value.get(\"score_breakdown\"))",
        "memory(result.memory())",
        "stringMap(result.optionRationales())",
        "new Memory(",
        "integerMap(payload.get(\"error_count\"))",
    )
    assert_java_file_markers(
        "practice-service/src/main/java/com/learningassistant/practice/infrastructure/mastery/MasteryLearningEventPublisher.java",
        "LearningEventsRequest",
        "AppendLearningEventsResponse",
        "Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS",
        "Contracts.buildRequest(",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
        "apiRequest.body()",
        "PRACTICE_ATTEMPT_SUBMITTED_EVENT_TYPE = Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED",
        "accepted(apiRequest, response.statusCode(), 1, accepted)",
        "response.accepted().equals(Math.max(0, requestedEvents))",
    )
    assert_java_file_markers(
        "practice-service/src/main/java/com/learningassistant/practice/infrastructure/mastery/ConversationMasteryEvaluationRequester.java",
        "MasteryEvaluationRequest",
        "InternalAiJobResponse",
        "Contracts.InternalAiJobResponseStatuses.PENDING",
        "Contracts.InternalAiJobResponseStatuses.COMPLETED",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "Contracts.buildRequest(",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
        "apiRequest.body()",
        "PRACTICE_ATTEMPT_SUBMITTED_EVENT_TYPE = Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED",
        "accepted(apiRequest, response.statusCode(), accepted)",
        "accepted(Contracts.ApiRequest apiRequest",
        "response.retryAfterMs()",
        "response.retryable()",
        "boolean completedAck",
        "!response.response().isEmpty()",
    )
    assert_java_file_markers(
        "mastery-service/src/main/java/com/learningassistant/mastery/infrastructure/conversation/ConversationMasteryEvaluationRequester.java",
        "MasteryEvaluationRequest",
        "InternalAiJobResponse",
        "Contracts.InternalAiJobResponseStatuses.PENDING",
        "Contracts.InternalAiJobResponseStatuses.COMPLETED",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "Contracts.buildRequest(",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
        "apiRequest.body()",
        "accepted(apiRequest, response.statusCode(), accepted)",
        "accepted(Contracts.ApiRequest apiRequest",
        "response.retryAfterMs()",
        "response.retryable()",
        "boolean completedAck",
        "!response.response().isEmpty()",
        "canonicalEventType",
        "payload.put(\"event_type\", canonicalEventType(event.eventType()))",
    )
    assert_java_file_markers(
        "mastery-service/src/main/java/com/learningassistant/mastery/application/MasteryApplicationService.java",
        "maxEventsPerBatch",
        "DEFAULT_EVENTS_PER_EVALUATION_BATCH",
        "MAX_EVENTS_PER_EVALUATION_BATCH",
        "LearningCenterResult",
        "LearningCenterSubject",
        "LearningCenterStatusCounts",
        "TRUE_VALUES",
        "FALSE_VALUES",
        "canonicalEventType",
        "replaceAll(\"(?<!^)(?=[A-Z])\", \"_\")",
        "Contracts.LearningCenterImportanceLevels.MEDIUM",
        "Contracts.LearningCenterExamFrequencies.MEDIUM",
        "Contracts.LearningCenterTestStatuses.TESTED",
        "Contracts.LearningCenterStatuses.WEAK",
        "Contracts.LearningCenterNextMoveActions.REVIEW_WEAK",
        "Contracts.LearningCenterNextMoveActions.PRACTICE_LEARNING",
        "Contracts.LearningCenterNextMoveRecommendedActions.NONE",
        "Contracts.KnowledgeMasteryLevels.ALL",
        "Contracts.KnowledgeMasteryLevels.WEAK",
        "Contracts.LearningEventTypes.NEXT_STEP_RECOMMENDED",
        "LEARNING_EVENT_TYPE_ALIASES",
        "Contracts.LearningEventTypes.ALL.contains(normalized)",
        "snapshots.stream().filter(snapshot -> snapshot.attemptCount() > 0).count()",
        "learningCenterStatus(",
        "knowledgeMasteryLevel(",
    )
    assert_java_file_markers(
        "mastery-service/src/test/java/com/learningassistant/mastery/application/MasteryApplicationServiceTest.java",
        "appendEventsCanonicalizesEventTypeAliasesAtFactBoundary",
        '"qa.exposure"',
        '"practice-attempt"',
        '"masteryUpdated"',
        "Contracts.LearningEventTypes.EVIDENCE_USED",
        "Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED",
        "Contracts.LearningEventTypes.MASTERY_UPDATED",
        "appendEventsSkipsNonContractEventTypesAtFactBoundary",
        '"custom.experimental.event"',
        "Contracts.LearningEventTypes.QUESTION_ANSWERED",
        "learningCenterAggregateCountsTestedAndUntestedConceptSnapshots",
        "subject.testedCount()",
        "subject.untestedCount()",
    )
    assert_java_file_markers(
        "mastery-service/src/main/java/com/learningassistant/mastery/interfaces/api/MasteryContractMapper.java",
        "learningCenterSubject",
        "learningCenterChapter",
        "learningCenterTopic",
        "learningCenterConcept",
        "learningCenterStatusCounts",
    )
    assert_java_file_markers(
        "mastery-service/src/main/java/com/learningassistant/mastery/infrastructure/conversation/MasteryEvaluationTriggerScheduler.java",
        "max-events-per-batch",
        "triggerPendingMasteryEvaluations(\"\", \"\", batchSize, maxEventsPerBatch)",
    )
    assert_java_file_markers(
        "mastery-service/src/test/java/com/learningassistant/mastery/infrastructure/conversation/MasteryEvaluationTriggerSchedulerTest.java",
        "usesConfiguredBatchSizingWhenEnabled",
        "clampsInvalidConfiguredBatchSizingBeforeCallingApplicationService",
        "doesNotCallApplicationServiceWhenDisabled",
        "swallowsApplicationFailureSoSchedulerThreadSurvives",
        "triggerPendingMasteryEvaluations(\"\", \"\", 25, 7)",
        "triggerPendingMasteryEvaluations(\"\", \"\", 1, 1)",
    )
    assert_java_file_markers(
        "mastery-service/src/test/java/com/learningassistant/mastery/interfaces/api/InternalMasteryControllerTest.java",
        "triggerPendingEvaluationsDefaultsEmptyRequestToConfiguredBatchSizing",
        "triggerPendingEvaluationsClampsInvalidConfiguredBatchSizing",
        "new InternalMasteryController(service, 25, 7)",
        "triggerPendingMasteryEvaluations(\"\", \"\", 25, 7)",
        "new InternalMasteryController(service, 0, -3)",
        "triggerPendingMasteryEvaluations(\"\", \"\", 1, 1)",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/practice/HttpPracticePackRecorder.java",
        "GeneratedPracticePackRequest",
        "InternalPracticePackResponse",
        "Contracts.PracticeGenerationStatuses.COMPLETED",
        "Contracts.QuizRequestActions.GENERATE_PRACTICE_PACK",
        "Contracts.QuizRequestIntents.QUIZ_GENERATION",
        "Contracts.QuizRequestSources.EXPLICIT_USER_INPUT",
        "Contracts.QuizQuestionTypes.SINGLE_CHOICE",
        "Contracts.PracticeGenerationStatuses.ALL",
        "response.items().size() != request.items().size()",
        "generationStatus(request.generationStatus())",
        "generationStatus(response.generationStatus())",
        "Contracts.InternalPracticeGenerationStatus.class",
        "List<Contracts.AiQuizItem>",
        "internalQuizItems(result.quizItems())",
        "Contracts.InternalQuizRequestResolution.class",
        'finalResponse.get("generation_status")',
        "toolInvocationTrace(result, finalResponse)",
        'finalResponse.get("tool_invocation_trace")',
        "Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey()",
        "Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK",
        "Contracts.buildRequest(",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
        "apiRequest.body()",
        "accepted(apiRequest, response.statusCode(), payload, accepted)",
        "accepted(Contracts.ApiRequest apiRequest",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/practice/HttpPracticePackRecorderTest.java",
        "Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        'containsEntry("status", "degraded")',
        "postsGeneratedPracticePackWithFinalResponseToolInvocationTraceFallback",
        'containsEntry("toolCallCount", "2")',
        'containsEntry("quality_bucket", "silver")',
        "Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey()",
        "generationStatus(\"queued\")",
        "internalQuizItem(\"q1\")",
        "new Contracts.InternalPracticeGenerationStatus(",
        "request.generationStatus().status()",
        "Contracts.PracticeGenerationStatuses.DEGRADED",
        "accepted(apiRequest, 202, request",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/mastery/HttpMasteryLearningEventPublisher.java",
        "LearningEventsRequest",
        "AppendLearningEventsResponse",
        "Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS",
        "Contracts.buildRequest(",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
        "apiRequest.body()",
        "LEARNING_EVENT_TYPE_ALIASES",
        "Contracts.LearningEventTypes.ALL.contains(normalized)",
        "canonicalEventType",
        "normalized.put(\"event_type\", eventType)",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/mastery/HttpMasteryLearningEventPublisherTest.java",
        "Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        '"mastery.updated"',
        '"mastery_updated"',
        '"next.step.recommended"',
        '"next_step_recommended"',
        "normalizesLegacyAliasesToGeneratedTypesAndDropsUnknownEvents",
        '"qa.exposure"',
        '"practice-attempt"',
        '"custom.experimental.event"',
        "Contracts.LearningEventTypes.EVIDENCE_USED",
        "Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED",
        "accepted(apiRequest, 200, 1",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/knowledge/KnowledgeServiceRetrievalProviderTest.java",
        "Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        "assertThat(requestPath).hasValue(apiRequest.path())",
        "sendResponseHeaders(201",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/settings/SettingsServiceModelSelectionProviderTest.java",
        "Contracts.PublicApiOperations.GET_MODEL_SETTINGS",
        "Contracts.buildPublicApiRequest(",
        'request.path()).isEqualTo("/api/settings/model/health?chat_model=deepseek%20v4")',
        "Contracts.InternalApiOperations.GET_AI_WORKER_HEALTH",
        "Contracts.ModelSwitchingStatuses.AVAILABLE",
        "settings_invalid_model_switching_status",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        "settings_status_201",
    )
    assert_java_file_markers(
        "identity-service/src/test/java/com/learningassistant/identity/interfaces/api/AuthControllerContractTest.java",
        "publicAuthRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.SEND_REGISTER_CODE",
        "Contracts.PublicApiOperations.COMPLETE_REGISTER",
        "Contracts.PublicApiOperations.LEGACY_REGISTER",
        "Contracts.PublicApiOperations.LOGIN",
        "Contracts.PublicApiOperations.REFRESH",
        "Contracts.PublicApiOperations.LOGOUT",
        "Contracts.PublicApiOperations.CHANGE_PASSWORD",
        "Contracts.PublicApiOperations.ME",
        "Contracts.PublicApiOperations.WECHAT_MINI_LOGIN",
        "Contracts.PublicApiOperations.WECHAT_MINI_REFRESH",
        "Contracts.PublicApiOperations.WECHAT_MINI_LOGOUT",
        "AuthController.class.getAnnotation(RequestMapping.class)",
        "stripApiPrefix",
        "assertResponseStatus",
        "HttpStatus.CREATED",
    )
    assert_java_file_markers(
        "identity-service/src/test/java/com/learningassistant/identity/interfaces/api/UserProfileControllerContractTest.java",
        "publicUserProfileRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.GET_USER_PROFILE",
        "Contracts.PublicApiOperations.UPDATE_USER_PROFILE",
        "UserProfileController.class.getAnnotation(RequestMapping.class)",
        "stripApiPrefix",
        "assertPathVariableNames",
    )
    assert_java_file_markers(
        "identity-service/src/test/java/com/learningassistant/identity/interfaces/api/InternalIdentityControllerTest.java",
        "internalIdentityRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.InternalApiOperations.GET_USER_BY_ID",
        "InternalIdentityController.class.getAnnotation(RequestMapping.class)",
        "prefixedMethodPath",
        "assertPathVariableNames",
    )
    assert_java_file_markers(
        "practice-service/src/test/java/com/learningassistant/practice/interfaces/api/PracticeControllerContractTest.java",
        "publicPracticeRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS",
        "Contracts.PublicApiOperations.LATEST_QUIZ",
        "Contracts.PublicApiOperations.CREATE_PRACTICE_PACK",
        "Contracts.PublicApiOperations.SUBMIT_PRACTICE_ATTEMPT",
        "submitPracticeAttemptPreservesCompleteMasteryEvaluationContract",
        "submitPracticeAttemptDropsMalformedMasteryEvaluationContract",
        "mastery_evaluation\", null",
        "\"answer_type\", \"essay\"",
        "\"invalid-score-breakdown\"",
        '"quality_bucket", "gold"',
        "Contracts.KnowledgeMasteryLevels.MASTERED",
        'additionalProperties()).containsEntry("adaptive_score", 0.91)',
        "assertPathVariableNames",
        "assertRequestParamNames",
        "containsExactlyInAnyOrderElementsOf(operation.queryParameters())",
    )
    assert_java_file_markers(
        "practice-service/src/test/java/com/learningassistant/practice/interfaces/api/InternalPracticeControllerTest.java",
        "internalPracticeRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.InternalApiOperations.CREATE_PRACTICE_PACK_INTERNAL",
        "Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK",
        "prefixedMethodPath",
        "InternalPracticeController.class.getAnnotation(RequestMapping.class)",
        'additionalProperties()).containsEntry("quality_bucket", "gold")',
        'additionalProperties()).containsEntry("graph_score", 0.91)',
        'additionalProperties()).containsEntry("notebook_id", "data-structure")',
    )
    assert_java_file_markers(
        "mastery-service/src/test/java/com/learningassistant/mastery/interfaces/api/MasteryControllerContractTest.java",
        "publicMasteryRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.USER_MEMORY",
        "Contracts.PublicApiOperations.KNOWLEDGE_MASTERY",
        "Contracts.PublicApiOperations.LEARNING_CENTER",
        "assertPathVariableNames",
        "assertRequestParamNames",
        "containsExactlyInAnyOrderElementsOf(operation.queryParameters())",
    )
    assert_java_file_markers(
        "mastery-service/src/test/java/com/learningassistant/mastery/interfaces/api/InternalMasteryControllerTest.java",
        "internalMasteryRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS",
        "Contracts.InternalApiOperations.TRIGGER_PENDING_MASTERY_EVALUATIONS",
        "prefixedMethodPath",
        "InternalMasteryController.class.getAnnotation(RequestMapping.class)",
        "assertResponseStatus",
        "HttpStatus.ACCEPTED",
    )
    assert_java_file_markers(
        "settings-service/src/test/java/com/learningassistant/settings/interfaces/api/SettingsControllerTest.java",
        "publicSettingsRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.GET_MODEL_SETTINGS",
        "Contracts.PublicApiOperations.UPDATE_MODEL_SETTINGS",
        "Contracts.PublicApiOperations.MODEL_HEALTH",
        "Contracts.PublicApiOperations.LANGSMITH_HEALTH",
        "SettingsController.class.getAnnotation(RequestMapping.class)",
        "stripApiPrefix",
        "assertRequestParamNames",
        "containsExactlyInAnyOrderElementsOf(operation.queryParameters())",
    )
    assert_java_file_markers(
        "settings-service/src/main/java/com/learningassistant/settings/application/SettingsApplicationService.java",
        "Contracts.ModelSwitchingStatuses.AVAILABLE",
        "Contracts.ModelSwitchingStatuses.DEVELOPMENT",
    )
    assert_java_file_markers(
        "knowledge-service/src/test/java/com/learningassistant/knowledge/infrastructure/vector/AiWorkerVectorSearchProviderTest.java",
        "Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        "assertThat(requestPath).hasValue(apiRequest.path())",
        "sendResponseHeaders(201",
    )
    assert_java_file_markers(
        "practice-service/src/test/java/com/learningassistant/practice/infrastructure/mastery/MasteryLearningEventPublisherTest.java",
        "Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        "accepted(apiRequest, 200, 1",
    )
    assert_java_file_markers(
        "practice-service/src/test/java/com/learningassistant/practice/infrastructure/mastery/ConversationMasteryEvaluationRequesterTest.java",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        "accepted(apiRequest, 202, new InternalAiJobResponse",
    )
    assert_java_file_markers(
        "mastery-service/src/test/java/com/learningassistant/mastery/infrastructure/conversation/ConversationMasteryEvaluationRequesterTest.java",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "Contracts.buildRequest(",
        "server.createContext(apiRequest.path()",
        "assertThat(requestMethod).hasValue(apiRequest.method())",
        '"qa.exposure"',
        "Contracts.LearningEventTypes.EVIDENCE_USED",
        "accepted(apiRequest, 202, new InternalAiJobResponse",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/RabbitAiTaskPublisher.java",
        "Contracts.AiTaskCommand",
        "AiMessagingContractDefaults.exchangeOrDefault(exchange)",
        '@Value("${learning.ai.exchange:}")',
        "Contracts.AiTaskChannels.QA_REQUEST.routingKey()",
        "command.taskType().wireValue()",
        "command.sourcePolicy().wireValue()",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiMessagingContractDefaults.java",
        "Contracts.aiTaskExchange(Contracts.AiTaskChannels.QA_REQUEST)",
        "exchangeOrDefault",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiMessagingConfiguration.java",
        "AiMessagingContractDefaults.exchangeOrDefault(exchange)",
        '@Value("${learning.ai.exchange:}")',
        "Contracts.AiTaskChannels.QA_RESULT.routingKey()",
        "Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey()",
        "Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey()",
        "qaRequestDeadLetterQueue",
        "practiceRequestDeadLetterQueue",
        "masteryRequestDeadLetterQueue",
        "qaRequestDeadLetterBinding",
        "practiceRequestDeadLetterBinding",
        "masteryRequestDeadLetterBinding",
        "qaResultDeadLetterQueue",
        "practiceResultDeadLetterQueue",
        "masteryResultDeadLetterQueue",
        "qaResultDeadLetterBinding",
        "practiceResultDeadLetterBinding",
        "masteryResultDeadLetterBinding",
        'queueName + ".dlq"',
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListener.java",
        "Contracts.AiTaskResult",
        '@RabbitListener(queues = "${learning.ai.queue.qa-result}")',
        '@RabbitListener(queues = "${learning.ai.queue.practice-result}")',
        '@RabbitListener(queues = "${learning.ai.queue.mastery-result}")',
        'listValue(finalResponse, "tool_calls")',
        'listValue(finalResponse, "trace_records")',
        "toolInvocationTrace(result, finalResponse)",
        'mapValue(finalResponse, "tool_invocation_trace")',
        'metricsValue(result, "latency_ms")',
        "job.status() != ChatJobStatus.PENDING",
        "ignoring AI result for terminal chat job",
        "markFailedPendingOnly",
        "workerFailureError",
        "retryableWorkerFailure",
        "pending transition was already consumed",
        "resultPolicyError",
        "responseContractError",
        "aiResultContractViolation",
        "defaultQuestionTypeForJob",
        "defaultRouteForJob",
        "Contracts.ChatResponseQuestionTypes.ALL",
        "Contracts.ChatResponseRoutes.ALL",
        "practiceGenerationContractError",
        "practice_generation_result_contract_violation",
        "Contracts.PracticeGenerationStatuses.NEEDS_CLARIFICATION",
        "Contracts.QuizOptionKeys.ALL",
        "Contracts.AiTaskChannels.QA_RESULT.routingKey()",
        "Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey()",
        "Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey()",
        "practice quiz options must contain exactly A/B/C/D.",
        "notebookOnlyQaJob",
        "Contracts.SourcePolicies.NOTEBOOK_ONLY",
        "notebook_only_external_source_used",
        "notebook_only_insufficient_evidence_violation",
        "externalEvidenceMergedIntoAnswer",
        "externalEvidenceJudgeAccepted",
        "external_evidence_requires_judge",
        '"external".equals(sourceUsage)',
        "hasExternalEvidenceRefs(result)",
        "REALTIME_OR_FRESH",
        "Contracts.ChatResponseQuestionTypes.CONCEPT",
        "Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION",
        "Contracts.ChatResponseQuestionTypes.MASTERY_EVALUATION",
        "Contracts.ChatResponseRoutes.EXPLAIN",
        "Contracts.ChatResponseRoutes.PRACTICE",
        "Contracts.ChatResponseRoutes.MASTERY",
        '"chat_response_contract_violation"',
        '"job_id"',
        "failed to persist generated practice pack",
        "failed to publish {} learning events",
        "QA_OUTPUT_EVENT_TYPES",
        "qaOutputEvents",
        "MASTERY_OUTPUT_EVENT_TYPES",
        "masteryOutputEvents",
        "LEARNING_EVENT_TYPE_ALIASES",
        "Contracts.LearningEventTypes.QUESTION_ANSWERED",
        "Contracts.LearningEventTypes.CONCEPT_EXPLAINED",
        "Contracts.LearningEventTypes.EVIDENCE_USED",
        "Contracts.LearningEventTypes.TOOL_FALLBACK_USED",
        "Contracts.LearningEventTypes.INSUFFICIENT_EVIDENCE",
        "Contracts.LearningEventTypes.ANSWER_REPAIRED",
        "Contracts.LearningEventTypes.MASTERY_UPDATED",
        "Contracts.LearningEventTypes.NEXT_STEP_RECOMMENDED",
        "normalizedOutputEvent",
        "canonicalEventType",
        "Contracts.LearningEventTypes.ALL.contains(normalized)",
        "normalized.put(\"event_type\", eventType)",
        "Contracts.ChatResponseStatuses.COMPLETED",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListenerTest.java",
        "qaResultCompletesJobAndPublishesOnlyQaLearningEventsOnce",
        "rejectedQaResultDoesNotPublishLearningEvents",
        "qaResultWithNonContractQuestionTypeFailsJobBeforePublishingLearningEvents",
        '"question_answered"',
        '"concept.explained"',
        '"qa.exposure"',
        "Contracts.LearningEventTypes.EVIDENCE_USED",
        '"question_generated"',
        "masteryResultOnlyPublishesMasteryGraphOutputEvents",
        "qaResultFallsBackToFinalResponseToolInvocationTrace",
        "masteryResultDefaultsPublicClassificationFromDurableJobRoute",
        "practiceResultDefaultsPublicClassificationFromDurableJobRoute",
        "containsEntry(\"notebook_id\", \"computer-network\")",
        "containsEntry(\"source_type\", \"ai_worker\")",
        "completedResponse.quizRequest()",
        "finalResponse().get(\"quiz_request\")",
        "practiceResultWithNonContractPublicRouteFailsJobBeforeRecordingGeneratedPack",
        "practiceResultWithIncompleteGeneratedOptionsFailsJobBeforeCompletionAndRecording",
        "practiceResultWithBlankGeneratedOptionTextFailsJobBeforeCompletionAndRecording",
        "practiceResultNeedsClarificationCanCompleteWithoutQuizItemsOrRecordingPack",
        "failedPracticeResultNormalizesSparseWorkerErrorBeforePolling",
        "failedQaResultInfersRetryableWorkerErrorMetadata",
        "validQuizItem",
        "notebookOnlyQaResultWithExternalSourceUsageIsRejectedEvenWithAcceptedJudge",
        "notebookOnlyQaResultWithExternalEvidenceRefIsRejectedEvenWithNotebookSourceUsageAndAcceptedJudge",
        "notebookOnlyQaResultWithInternalVectorSearchTraceCanCompleteWithNotebookEvidence",
        "Contracts.AiTaskResultStatuses.COMPLETED",
        "Contracts.AiTaskResultStatuses.FAILED",
        '"practice_attempt_submitted"',
        '"next.step.recommended"',
        '"next_step_recommended"',
        '"external:accepted-but-not-notebook"',
        '"source_usage", "external"',
        '"vector_search"',
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/persistence/JpaChatJobSpringRepository.java",
        "PESSIMISTIC_WRITE",
        "findByJobIdForUpdate",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/persistence/JpaChatJobRepositoryAdapter.java",
        "public boolean markCompleted",
        "public boolean markFailed",
        "findByJobIdForUpdate",
        "JpaChatJobEntity::isPending",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/application/ChatApplicationService.java",
        "existingClientRequestJob(request, jobId)",
        "findByJobId(jobId)",
        "chatResponseForExistingJob(requireSameUser(existing, request.userId()))",
        "requestFromJobPayload(job)",
        "decisionFromJobPayload(job)",
        "idempotent_client_request_id_replay",
        "awaitInlineJobResult(request, decision, existingOrCreated)",
        "properties.inlineBudgetSeconds()",
        "properties.aiTaskDeadlineMs()",
        "markAiTaskPublishFailed",
        "normalizedFailureError",
        "retryableFailure",
        '"job_id"',
        '"ai_task_publish_failed"',
        '"rabbitmq_publish_failed"',
        "jobResponseForExistingJob(requireSameUser(existing, userId))",
        "expirePendingJob(job)",
        '"chat_job_expired"',
        "errorRetryable(error",
        "errorReason(error",
        "publicRoute",
        "Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION",
        "Contracts.ChatResponseQuestionTypes.META_TOOL_USAGE",
        "Contracts.ChatResponseQuestionTypes.SIMPLE_FACT",
        "Contracts.ChatResponseQuestionTypes.REALTIME_OR_FRESH",
        "Contracts.ChatResponseQuestionTypes.CONCEPT",
        "Contracts.ChatResponseRoutes.FAST",
        "Contracts.ChatResponseRoutes.META",
        "Contracts.ChatResponseRoutes.LIMITED",
        "Contracts.ChatResponseRoutes.PRACTICE",
        "Contracts.ChatResponseRoutes.EXPLAIN",
        "Contracts.ChatResponseStatuses.PENDING",
        "Contracts.ChatResponseStatuses.FAILED",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/domain/ChatJobStatus.java",
        "Contracts.ChatJobResponseStatuses.PENDING",
        "Contracts.ChatJobResponseStatuses.COMPLETED",
        "Contracts.ChatJobResponseStatuses.FAILED",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/application/ChatApplicationServiceTest.java",
        "aiTaskPublishFailureMarksDurableJobFailedAndDuplicateDoesNotRepublish",
        "practiceGenerationReturnsPendingPracticeRouteAndPublishesPracticeTask",
        "practiceGenerationFailureKeepsPracticeClassificationAndDoesNotRepublish",
        "duplicateClientRequestIdReusesDurableJobBeforeDirectDecision",
        "response.route()).isEqualTo(\"practice\")",
        "first.questionType()).isEqualTo(\"practice_generation\")",
        "duplicate.route()).isEqualTo(\"practice\")",
        "duplicate.finalAnswer()).isNotEqualTo(\"2\")",
        "masteryEvaluationPublishFailureMarksDurableJobFailedAndDuplicateDoesNotRepublish",
        "Contracts.ChatResponseStatuses.PENDING",
        "Contracts.ChatResponseStatuses.COMPLETED",
        "Contracts.ChatResponseStatuses.FAILED",
        "Contracts.ChatJobResponseStatuses.COMPLETED",
        "Contracts.ChatJobResponseStatuses.FAILED",
        "Contracts.InternalAiJobResponseStatuses.PENDING",
        "Contracts.InternalAiJobResponseStatuses.FAILED",
        '"ai_task_publish_failed"',
        '"rabbitmq_publish_failed"',
        "attempts).hasSize(1)",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/interfaces/api/ChatControllerContractTest.java",
        "publicChatRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.PublicApiOperations.STREAM_CHAT",
        "Contracts.PublicApiOperations.CHAT_SYNC",
        "Contracts.PublicApiOperations.GET_CHAT_JOB",
        "Contracts.PublicApiOperations.POLL_CHAT_JOB",
        "Contracts.PublicApiOperations.LIST_SESSIONS",
        "Contracts.PublicApiOperations.DELETE_SESSION",
        "MediaType.TEXT_EVENT_STREAM_VALUE",
        "Contracts.ChatJobResponseStatuses.PENDING",
        "jobPollingUsesGeneratedJobResponseContract",
        "sourcePolicyRejectsUnknownNonBlankWireValue",
        "chatSyncRejectsUnknownSourcePolicyBeforeDispatch",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/interfaces/api/ChatControllerSseTest.java",
        "streamChatRejectsUnknownSourcePolicyBeforeDispatch",
        "unsupported source_policy: notebook-only",
        '"X-Source-Policy"',
        "Contracts.ChatResponseStatuses.PENDING",
        "Contracts.ChatResponseStatuses.FAILED",
        '\\"retry_after_ms\\":75',
        '\\"streaming_mode\\":\\"sync\\"',
        '\\"is_synthetic_delta\\":true',
        '\\"execution_mode\\":\\"direct_answer\\"',
        '\\"tool_invocation_trace\\":{\\"didUseAnyTool\\":false}',
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/ApiExceptionHandler.java",
        "contentType(MediaType.APPLICATION_JSON)",
        "ErrorResponse",
        "validation_error",
    )
    assert_java_file_markers(
        "conversation-service/src/test/java/com/learningassistant/conversation/interfaces/api/InternalConversationControllerTest.java",
        "internalConversationRoutesStayAlignedWithGeneratedOpenApiOperations",
        "Contracts.InternalApiOperations.GET_CONVERSATION_TRACE",
        "Contracts.InternalApiOperations.START_MASTERY_EVALUATION",
        "InternalConversationController.class.getAnnotation(RequestMapping.class)",
        "prefixedMethodPath",
        "assertPathVariableNames",
        "assertRequestParamNames",
        "Contracts.InternalAiJobResponseStatuses.PENDING",
        "startsMasteryEvaluationUsingGeneratedInternalContract",
    )
    assert_java_file_markers(
        "shared-contracts/src/main/java/com/learningassistant/contracts/chat/ChatResponse.java",
        "Contracts.ChatResponseStatuses.COMPLETED",
    )
    assert_java_file_markers(
        "shared-contracts/src/main/java/com/learningassistant/contracts/ai/AiTaskResult.java",
        "Contracts.AiTaskResultStatuses.COMPLETED",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/knowledge/KnowledgeServiceRetrievalProvider.java",
        "Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT",
        "Contracts.buildRequest",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/settings/SettingsServiceModelSelectionProvider.java",
        "Contracts.PublicApiOperations.GET_MODEL_SETTINGS",
        "Contracts.ModelSwitchingStatuses.AVAILABLE",
        "Contracts.ModelSwitchingStatuses.DEVELOPMENT",
        "settings_invalid_model_switching_status",
        "Contracts.buildPublicApiRequest",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
    )
    assert_java_file_markers(
        "mastery-service/src/main/java/com/learningassistant/mastery/application/MasteryApplicationService.java",
        "Contracts.LearningCenterFactSources.GRAPH",
    )
    assert_java_file_markers(
        "knowledge-service/src/main/java/com/learningassistant/knowledge/infrastructure/vector/AiWorkerVectorSearchProvider.java",
        "Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR",
        "Contracts.buildRequest",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())",
        "apiRequest.method()",
    )
    assert_java_file_markers(
        "conversation-service/src/main/java/com/learningassistant/conversation/interfaces/api/InternalConversationController.java",
        "ConversationTraceResponse",
        '@GetMapping("/sessions/{session_id}/trace")',
        '@RequestParam("user_id") String userId',
        "getLatestTrace(userId, sessionId)",
        "toConversationTraceResponse",
    )
    assert_java_file_markers(
        profile,
        '@RequestMapping("/api/users/{user_id}/profile")',
        '@GetMapping',
        '@PutMapping',
    )
    assert_java_file_markers(
        settings,
        '@RequestMapping("/api/settings")',
        '@GetMapping("/model")',
        '@PutMapping("/model")',
        '@GetMapping("/model/health")',
        '@GetMapping("/observability/langsmith/health")',
    )
    assert_java_file_markers(
        "gateway-service/src/main/java/com/learningassistant/gateway/interfaces/api/GatewayProxyController.java",
        "Contracts.PublicApiOperations.STREAM_CHAT",
        "Contracts.PublicApiOperations.UPLOAD_URLS",
        "Contracts.PublicApiOperations.MODEL_HEALTH",
        "Contracts.PublicApiOperations.LANGSMITH_HEALTH",
        "Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.ME)",
        "HttpMethod.valueOf(apiRequest.method())",
        "operation.queryParameters().containsAll(queryParamNames)",
        "Contracts.ErrorResponse",
        "new ErrorResponse(",
        "writeValueAsBytes(error)",
        "Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode().value())",
        "identity_auth_unavailable",
        "gateway_upstream_unavailable",
        "matchesPublicOperation",
        "operation.method()",
        "PATH_PARAM_PATTERN",
    )
    assert_java_file_markers(
        "gateway-service/src/test/java/com/learningassistant/gateway/interfaces/api/GatewayProxyControllerTest.java",
        "publicApiCutoverRoutesReachExpectedServicesAfterAuthentication",
        "routeCase(Contracts.PublicApiOperations.WECHAT_MINI_LOGIN",
        "routeCase(Contracts.PublicApiOperations.CHAT_SYNC",
        "routeCase(Contracts.PublicApiOperations.UPLOAD_URLS",
        "routeCase(Contracts.PublicApiOperations.GET_USER_PROFILE",
        "routeCase(Contracts.PublicApiOperations.SUBMIT_PRACTICE_ATTEMPT",
        "routeCase(Contracts.PublicApiOperations.LEARNING_CENTER",
        "routeCase(Contracts.PublicApiOperations.MODEL_HEALTH",
        "routeCase(Contracts.PublicApiOperations.LANGSMITH_HEALTH",
        "Contracts.PublicApiOperations.ALL.stream()",
        "coveredOperationIds",
        "publicOperationIds",
        "Contracts.buildPublicApiPath(operation, params)",
        "Contracts.buildPublicApiRequest(",
        "generatedContractPathBuilderValidatesDeclaredQueryParameters",
        "protectedPathReturnsUnauthorizedWhenAuthMeUsesNonContractSuccessStatus",
        "protectedPathReturnsBadGatewayWhenIdentityAuthProbeTransportFails",
        "protectedPathReturnsBadGatewayWhenDownstreamTransportFailsAfterAuthentication",
        "identity_auth_unavailable",
        "gateway_upstream_unavailable",
        "Contracts.PublicApiOperations.LATEST_QUIZ.queryParameters()",
        "Contracts.PublicApiOperations.KNOWLEDGE_MASTERY.queryParameters()",
        "Contracts.PublicApiOperations.PRACTICE_RECOMMENDATIONS.queryParameters()",
        "Unknown path param subject_id for latestQuiz",
        "Missing path param user_id for latestQuiz",
        "Unknown query param notebook_id for latestQuiz",
        "protectedGeneratedQueryParametersRouteAfterAuthentication",
        "undeclaredPublicQueryParameterReturnsBadGatewayWithoutAuthentication",
        "nonContractPublicNeighborPathReturnsBadGatewayWithoutAuthentication",
        "nonContractPublicMethodReturnsBadGatewayWithoutAuthentication",
        "nonContractPracticeRootReturnsBadGatewayWithoutAuthentication",
        "nonContractAuthRootReturnsBadGatewayWithoutForwarding",
        "assertGatewayError",
        'containsEntry("code"',
        'containsEntry("reason"',
        'containsEntry("detail"',
        'containsEntry("error"',
    )
    assert_repository_file_markers(
        "scripts/smoke_java_stack.py",
        "run_settings_smoke",
        '"smoke-notebook-only-fresh"',
        '"X-Source-Policy"',
        '"smoke-fresh-with-web-"',
        '"web_search_attempted"',
        "force_failed_fresh_chat",
        '"X-Request-ID"',
        "poll_job_until_failed",
        '"smoke_forced_ai_failure"',
        'build_public_api_request',
        'build_public_service_api_request',
        'build_internal_api_request',
        "class ContractPath(str)",
        "def build_request(",
        "_apply_contract_request",
        'f"{path.scope} operation {path.operation_id} requires {contract_method}',
        "api_request.get(\"body\")",
        "assert_register_code_flow_and_cooldown",
        'public_path("sendRegisterCode")',
        "register code retry must return remaining cooldown seconds",
        'public_path("completeRegister")',
        '"code register cookie session user"',
        'internal_path("getAiWorkerHealth")',
        'ai_task_routing_key(channel_name)',
        'publish_ai_result(ctx, "qaResult"',
        '"source_usage": "open_tools"',
        '"https://example.test/smoke-unjudged"',
        '"url_evidence_ref_only"',
        'internal_path("persistGeneratedPracticePack")',
        '"smoke-unjudged-external-"',
        "pause_qa_request_routing",
        "resume_qa_request_routing",
        "pause_practice_generate_request_routing",
        "resume_practice_generate_request_routing",
        "pause_mastery_evaluate_request_routing",
        "resume_mastery_evaluate_request_routing",
        "update_ai_request_binding",
        "ai_task_request_queue_name",
        "JAVA_STACK_QA_REQUEST_QUEUE",
        "JAVA_STACK_PRACTICE_GENERATE_REQUEST_QUEUE",
        "JAVA_STACK_MASTERY_EVALUATE_REQUEST_QUEUE",
        'publish_ai_result(ctx, "masteryEvaluateResult"',
        "smoke-mastery-result-event-",
        "wait_for_mastery_projection",
        '"external_evidence_policy_violation"',
        '"external_evidence_requires_judge"',
        '"notebook-isolation"',
        "assert_admin_gated_public_error",
        "public notebook create",
        "public notebook update",
        "public notebook knowledge generation",
        '"smoke-meta-tool-usage"',
        '"meta_tool_usage"',
        '"smoke-internal-trace-"',
        'internal_path("getConversationTrace"',
        '"user_id": ctx.user_id',
        '"user_id": other_user_id',
        '"toolCallCount": 1',
        '"smoke-spoofed-auth-header"',
        '"X-Authenticated-User-ID": "spoofed-user"',
        '"smoke-user-mismatch"',
        '"user_mismatch"',
        '"smoke-profile-mismatch"',
        "mismatched profile user reason",
        '"smoke-chat-practice-generation"',
        '"practice_generation"',
        '"chat-routed practice_generation quiz_request"',
        '"practice generation smoke quiz item {index} source_type"',
        '"QuestionGenerationGraph"',
        '"smoke-malformed-practice-result-"',
        'publish_ai_result(ctx, "practiceGenerateResult"',
        '"practice_generation_contract_violation"',
        '"practice_generation_result_contract_violation"',
        '"smoke-wrong-qa-classification-"',
        "wrong QA classification failure reason",
        "qa_result_wrong_public_classification",
        '"smoke-worker-route-mismatch-"',
        'publish_ai_command(ctx, "practiceGenerateRequest"',
        '"worker_request_channel_mismatch"',
        '"ai_task_route_mismatch"',
        'public_path("userMemory"',
        '"smoke-mastery-mismatch"',
        "mismatched memory reason",
        'public_path("knowledgeMastery"',
        '"smoke-practice-mismatch"',
        "mismatched latest quiz reason",
        'public_path("getModelSettings")',
        'public_path("modelHealth")',
        'public_path("langsmithHealth")',
        'public_path("updateModelSettings")',
        "public settings model update",
        '"chat_model"',
        '"has_api_key"',
    )
    assert_repository_file_markers(
        "java-services/conversation-service/src/main/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListener.java",
        "ResultChannel.PRACTICE_GENERATION",
        "resultChannelMatchesJob",
        '"ai_result_route_mismatch"',
        '"result_channel"',
        '"job_route"',
    )
    assert_repository_file_markers(
        "java-services/conversation-service/src/test/java/com/learningassistant/conversation/infrastructure/messaging/AiResultListenerTest.java",
        "practiceResultCannotCompleteQaJobWithSameTaskId",
        "Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey()",
        '"QA_GRAPH"',
        '"ai_result_route_mismatch"',
    )
    assert_repository_file_markers(
        "Makefile",
        "JAVA_MAVEN_IMAGE",
        "DOCKER_BUILDKIT=1 docker build --progress=plain",
        '--build-arg JAVA_MAVEN_IMAGE="$(JAVA_MAVEN_IMAGE)"',
        "-f java-services/Dockerfile.test",
        "building Java service test image with Docker BuildKit Maven cache",
    )
    assert_repository_file_markers(
        "java-services/Dockerfile.test",
        "# syntax=docker/dockerfile:1.7",
        "mvn test",
        "type=cache,id=learning-java-maven-repository",
        "sharing=locked",
    )


def assert_ai_worker_internal_contract_surface() -> None:
    assert_repository_file_markers(
        "contracts/generated/python/runtime.py",
        "PUBLIC_API_OPERATIONS",
        "INTERNAL_API_OPERATIONS",
        "'latestQuiz': {'method': 'GET', 'path': '/users/{user_id}/quiz/latest', 'path_parameters': ['user_id'], 'query_parameters': ['subject_id'], 'success_statuses': [200], 'deprecated': False, 'admin_gated': False}",
        "'searchAiWorkerPgvector': {'method': 'GET', 'path': '/internal/ai/vector-search', 'path_parameters': [], 'query_parameters': ['notebook_id', 'query', 'top_k', 'user_id'], 'success_statuses': [200], 'deprecated': False, 'admin_gated': False}",
        "_validate_path_parameters",
        "for key in params:",
        "Unknown path param {key} for {operation_id}",
        "str(value).strip() == \"\"",
        "for key in query:",
        "Unknown query param {key} for {operation_id}",
        "AI_TASK_CHANNELS",
        "AI_TASK_TYPES",
        "SOURCE_POLICIES",
        "AI_TASK_RESULT_STATUSES",
        "USER_STATUSES",
        "CHAT_RESPONSE_STATUSES",
        "CHAT_RESPONSE_QUESTION_TYPES",
        "CHAT_RESPONSE_ROUTES",
        "CHAT_JOB_RESPONSE_STATUSES",
        "EMBEDDING_CHUNK_STATUSES",
        "PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "PRACTICE_GENERATION_STATUSES",
        "NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS",
        "MODEL_SWITCHING_STATUSES",
        "LANGSMITH_HEALTH_STATUSES",
        "AI_WORKER_HEALTH_STATUSES",
        "LEARNING_CENTER_IMPORTANCE_LEVELS",
        "LEARNING_CENTER_EXAM_FREQUENCIES",
        "LEARNING_CENTER_STATUSES",
        "LEARNING_CENTER_TEST_STATUSES",
        "LEARNING_CENTER_NEXT_MOVE_ACTIONS",
        "LEARNING_CENTER_NEXT_MOVE_STATUSES",
        "LEARNING_CENTER_NEXT_MOVE_RECOMMENDED_ACTIONS",
        "LEARNING_CENTER_FACT_SOURCES",
        "KNOWLEDGE_MASTERY_LEVELS",
        "EMBEDDING_CHUNK_STATUSES",
        "LEARNING_EVENT_TYPES",
        "'QA': 'qa'",
        "'NOTEBOOK_ONLY': 'notebook_only'",
        "'COMPLETED': 'completed'",
        "'FAILED': 'failed'",
        "'ACTIVE': 'active'",
        "'PRACTICE_GENERATION': 'practice_generation'",
        "'PRACTICE': 'practice'",
        "'INSUFFICIENT_EVIDENCE': 'insufficient_evidence'",
        "'NEXT_STEP_RECOMMENDED': 'next_step_recommended'",
        "'DEGRADED': 'degraded'",
        "'NEEDS_CLARIFICATION': 'needs_clarification'",
        "'QUEUED': 'queued'",
        "'DUPLICATE': 'duplicate'",
        "'EMPTY': 'empty'",
        "'AVAILABLE': 'available'",
        "'DEVELOPMENT': 'development'",
        "'OK': 'ok'",
        "'DISABLED': 'disabled'",
        "'SDK_UNAVAILABLE': 'sdk_unavailable'",
        "'MEDIUM': 'medium'",
        "'WEAK': 'weak'",
        "'TESTED': 'tested'",
        "'UNTESTED': 'untested'",
        "'REVIEW_WEAK': 'review_weak'",
        "'PRACTICE_LEARNING': 'practice_learning'",
        "'START_HIGH_VALUE': 'start_high_value'",
        "'NONE': 'none'",
        "'READY': 'ready'",
        "def build_internal_api_path",
        "def build_public_api_request",
        "def build_public_service_api_path",
        "def build_public_service_api_request",
        "def build_internal_api_request",
        "def _build_api_request",
        '"success_statuses": list(operation.get("success_statuses") or [])',
        "def ai_task_routing_key",
        "'qaRequest': {'address': 'learning.ai/qa.request', 'routing_key': 'qa.request'}",
    )
    assert_repository_file_markers(
        "ai-worker/app/generated_contracts.py",
        "AiQuizItem",
        "AiQuizOption",
        "AiWorkerHealth",
        "EmbeddingBacklog",
        "EmbeddingChunk",
        "EmbeddingReadyRequest",
        "EvidenceChunk",
        "RetrievalContext",
        "build_public_api_request",
        "build_public_service_api_request",
        "build_internal_api_request",
        "build_internal_api_path",
        "ai_task_routing_key",
        "AI_TASK_TYPES",
        "SOURCE_POLICIES",
        "AI_TASK_RESULT_STATUSES",
        "USER_STATUSES",
        "CHAT_RESPONSE_QUESTION_TYPES",
        "CHAT_RESPONSE_ROUTES",
        "PRACTICE_GENERATION_STATUSES",
        "LANGSMITH_HEALTH_STATUSES",
        "AI_WORKER_HEALTH_STATUSES",
        "LEARNING_EVENT_TYPES",
        "QUIZ_OPTION_KEYS",
        "QUIZ_REQUEST_ACTIONS",
        "QUIZ_REQUEST_INTENTS",
        "QUIZ_REQUEST_SOURCES",
        "QUIZ_QUESTION_TYPES",
        "QUIZ_DIFFICULTIES",
        "QUIZ_TARGET_MODULES",
    )
    assert_repository_file_markers(
        "ai-worker/app/contracts.py",
        "AI_TASK_TYPES[\"QA\"]",
        "SOURCE_POLICIES[\"NOTEBOOK_ONLY\"]",
        "AI_TASK_RESULT_STATUSES[\"COMPLETED\"]",
        "class AiQuizItem",
        "Literal[\"A\", \"B\", \"C\", \"D\"]",
        "status=AiTaskResultStatus.FAILED",
    )
    assert_repository_file_markers(
        "ai-worker/tests/test_contracts.py",
        "test_worker_enums_use_generated_asyncapi_constants",
        "AI_TASK_TYPES[\"QA\"]",
        "SOURCE_POLICIES[\"OPEN_TOOLS\"]",
        "AI_TASK_RESULT_STATUSES[\"FAILED\"]",
        "test_result_parses_quiz_items_as_extensible_contract_models",
        "test_result_rejects_non_contract_quiz_option_key",
        "AI_WORKER_HEALTH_STATUSES[\"OK\"]",
        "CHAT_RESPONSE_QUESTION_TYPES[\"PRACTICE_GENERATION\"]",
        "CHAT_RESPONSE_ROUTES[\"PRACTICE\"]",
        "LEARNING_EVENT_TYPES[\"INSUFFICIENT_EVIDENCE\"]",
    )
    assert_repository_file_markers(
        "ai-worker/app/vector_search.py",
        "EvidenceChunk",
        "RetrievalContext",
        "AI_WORKER_HEALTH_STATUSES",
        "build_internal_api_request",
        'AI_WORKER_HEALTH_STATUSES["OK"]',
        'AI_WORKER_HEALTH_STATUSES["DEGRADED"]',
        "_bool_value",
        'AI_WORKER_VECTOR_SEARCH_PATH, AI_WORKER_VECTOR_SEARCH_SUCCESS_STATUS = _contract_get_route("searchAiWorkerPgvector")',
        'AI_WORKER_HEALTH_PATH, AI_WORKER_HEALTH_SUCCESS_STATUS = _contract_get_route("getAiWorkerHealth")',
        'request_spec["method"]',
        'request_spec.get("success_statuses")',
        "must be GET for ai-worker HTTP routing",
        "must declare exactly one success status",
    )
    assert_repository_file_markers(
        "ai-worker/app/knowledge_rebuild.py",
        "EmbeddingBacklog",
        "EmbeddingChunk",
        "EmbeddingReadyRequest",
        "EMBEDDING_CHUNK_STATUSES",
        "build_internal_api_request(\"listKnowledgeEmbeddingBacklog\"",
        "build_internal_api_request(",
        "expected_success_statuses=_success_statuses(request_spec)",
        "def _success_statuses",
        "knowledge-service returned HTTP {status_code} for {method} {url}; expected {expected}",
        "markKnowledgeEmbeddingReady",
        'EMBEDDING_CHUNK_STATUSES["PENDING"]',
        'EMBEDDING_CHUNK_STATUSES["READY"]',
        "partial_pgvector_upsert",
        "embedding_count_mismatch",
        'int(written) != len(collection_chunks)',
        "_bool_value(readiness.get(\"embedding_model_ready\")) is True",
    )
    assert_repository_file_markers(
        "ai-worker/tests/test_contracts.py",
        "test_knowledge_rebuild_partial_pgvector_upsert_does_not_mark_chunks_ready",
        "test_knowledge_rebuild_embedding_count_mismatch_does_not_upsert_or_mark_ready",
        "test_knowledge_rebuild_rejects_non_contract_success_status",
        "test_knowledge_rebuild_readiness_normalizes_string_false",
        "test_health_payload_reports_embedding_readiness_without_network_check",
        "expected_success_statuses",
        "returned HTTP 201 .* expected 200",
        "partial_pgvector_upsert",
        "embedding_count_mismatch",
        "mark_ready.assert_not_called()",
        'AI_WORKER_HEALTH_STATUSES["DEGRADED"]',
    )
    worker_markers = [
        "ai_task_exchange",
        "ai_task_routing_key",
        "AiTaskResultStatus.FAILED",
        "_failed_result_for_invalid_command",
        "ai_task_contract_violation",
        "ai_task_command_contract",
        "invalid_command_result",
        "requeue=not invalid_command_result",
        "_declare_dead_letter_queue(channel, queue_name, request_key)",
        'arguments={"x-dead-letter-exchange": f"{EXCHANGE}.dlx"}',
        'dead_letter_queue = f"{queue_name}.dlq"',
    ]
    if worker_uses_dynamic_ai_channel_inventory(ROOT / "ai-worker" / "app" / "worker.py"):
        worker_markers.extend([
            "AI_TASK_CHANNELS",
            "_result_channel_for",
            'request_channel.endswith("Request")',
        ])
    else:
        worker_markers.extend([
            'ai_task_routing_key("qaRequest")',
            'ai_task_routing_key("practiceGenerateResult")',
        ])
    assert_repository_file_markers("ai-worker/app/worker.py", *worker_markers)
    assert_repository_file_markers(
        "ai-worker/tests/test_contracts.py",
        "INTERNAL_API_OPERATIONS[\"searchAiWorkerPgvector\"][\"query_parameters\"]",
        "build_public_api_request",
        "build_public_service_api_request",
        "build_internal_api_request",
        "Unknown path param subject_id for markKnowledgeEmbeddingReady",
        "Missing path param chunk_id for markKnowledgeEmbeddingReady",
        "Unknown query param subject_id for searchAiWorkerPgvector",
        "test_worker_publishes_failed_result_for_invalid_command_with_task_id",
        "test_worker_dead_letters_invalid_command_when_contract_failure_result_publish_fails",
        "test_worker_main_declares_request_and_dead_letter_topology_from_generated_bindings",
        "test_practice_generation_runtime_disables_python_fact_persistence",
        "test_practice_generation_normalizes_contract_enums_and_option_keys",
        "test_practice_generation_rejects_non_contract_quiz_request_enum",
        "test_practice_generation_rejects_non_contract_option_key",
        "test_practice_generation_rejects_blank_question",
        "test_practice_generation_rejects_incomplete_options",
        "test_practice_generation_rejects_blank_option_text",
        "test_practice_generation_rejects_empty_completed_pack",
        "test_practice_generation_failed_status_returns_failed_result",
        "test_practice_generation_allows_needs_clarification_without_items",
        "test_mastery_evaluation_normalizes_only_graph_output_learning_events",
        "test_mastery_evaluation_normalizes_java_input_learning_event_aliases",
        "test_mastery_evaluation_runtime_uses_read_only_graph_boundary",
        "QUIZ_REQUEST_ACTIONS[\"GENERATE_PRACTICE_PACK\"]",
        "PRACTICE_GENERATION_STATUSES[\"COMPLETED\"]",
        "persist_generated_facts",
    )
    assert_repository_file_markers(
        "ai-worker/app/runtime.py",
        "_effective_allow_web",
        "SourcePolicy.NOTEBOOK_ONLY",
        "AiTaskResultStatus.COMPLETED",
        "_has_unjudged_external_answer_evidence",
        "external_evidence_requires_judge",
        "external_evidence_judgement",
        "MAX_ANSWER_REPAIR_ATTEMPTS",
        "max_repair_count=_max_answer_repair_attempts(command)",
        "answer_repair_retry_cap",
        "persist_generated_facts=False",
        "PRACTICE_GENERATION_CONTRACT_VIOLATION",
        "_normalize_practice_quiz_items",
        "_require_practice_generation_terminal_shape",
        "_practice_generation_failure_message",
        "_require_correct_option_in_options",
        "_require_complete_quiz_options",
        "_normalize_practice_quiz_request",
        "_normalize_practice_generation_status",
        "MASTERY_OUTPUT_EVENT_TYPES",
        "_normalize_mastery_output_learning_events",
        "_normalize_mastery_input_learning_events",
        "_mastery_input_event_type",
        "_canonical_event_type",
        "MASTERY_INPUT_EVENT_TYPES",
        "MASTERY_INPUT_EVENT_TYPE_ALIASES",
        "LEARNING_EVENT_TYPES[\"INSUFFICIENT_EVIDENCE\"]",
        "LEARNING_EVENT_TYPES[\"PRACTICE_ATTEMPT_SUBMITTED\"]",
        "LEARNING_EVENT_TYPES[\"EVIDENCE_USED\"]",
        "LEARNING_EVENT_TYPES[\"MASTERY_UPDATED\"]",
        "LEARNING_EVENT_TYPES[\"NEXT_STEP_RECOMMENDED\"]",
        '"qa_exposure": LEARNING_EVENT_TYPES["EVIDENCE_USED"]',
        '"practice_attempt": LEARNING_EVENT_TYPES["PRACTICE_ATTEMPT_SUBMITTED"]',
        "raw_learning_event_count",
        "QUIZ_OPTION_KEYS[\"A\"]",
        "PRACTICE_GENERATION_STATUSES[\"COMPLETED\"]",
        "QUIZ_REQUEST_ACTIONS[\"GENERATE_PRACTICE_PACK\"]",
        "QUIZ_REQUEST_INTENTS[\"QUIZ_GENERATION\"]",
        "QUIZ_REQUEST_SOURCES[\"EXPLICIT_USER_INPUT\"]",
        "QUIZ_QUESTION_TYPES[\"SINGLE_CHOICE\"]",
        "QUIZ_DIFFICULTIES[\"ADAPTIVE\"]",
        "QUIZ_TARGET_MODULES[\"PRACTICE\"]",
        "CHAT_RESPONSE_QUESTION_TYPES[\"CONCEPT\"]",
        "CHAT_RESPONSE_QUESTION_TYPES[\"PRACTICE_GENERATION\"]",
        "CHAT_RESPONSE_QUESTION_TYPES[\"MASTERY_EVALUATION\"]",
        "CHAT_RESPONSE_ROUTES[\"EXPLAIN\"]",
        "CHAT_RESPONSE_ROUTES[\"PRACTICE\"]",
        "CHAT_RESPONSE_ROUTES[\"MASTERY\"]",
    )
    assert_repository_file_markers(
        "backend/app/application/practice/pack_service.py",
        "persist_generated_facts: bool = True",
        "build_production_graph(candidate_generator=generator)",
        "build_graph(candidate_generator=generator)",
    )
    assert_repository_file_markers(
        "backend/tests/test_practice_pack_service.py",
        "test_default_generation_uses_production_graph",
        "test_can_disable_generation_fact_persistence_for_ai_worker_boundary",
    )
    assert_repository_file_markers(
        "ai-worker/Dockerfile",
        "COPY contracts ./contracts",
    )


def assert_typescript_runtime_contract_constants() -> None:
    if not TS_RUNTIME_CONTRACTS.exists():
        raise AssertionError(f"missing generated TypeScript runtime contract constants: {TS_RUNTIME_CONTRACTS.relative_to(ROOT)}")
    if not TS_RUNTIME_JS_CONTRACTS.exists():
        raise AssertionError(f"missing generated CommonJS runtime contract constants: {TS_RUNTIME_JS_CONTRACTS.relative_to(ROOT)}")
    text = TS_RUNTIME_CONTRACTS.read_text(encoding="utf-8")
    for marker in (
        "export const PUBLIC_API_PATHS",
        "export const INTERNAL_API_PATHS",
        "export const PUBLIC_API_OPERATIONS",
        "export const INTERNAL_API_OPERATIONS",
        "export const AI_TASK_CHANNELS",
        "export const AI_TASK_TYPES",
        "export const SOURCE_POLICIES",
        "export const AI_TASK_RESULT_STATUSES",
        "export const USER_STATUSES",
        "export const CHAT_RESPONSE_STATUSES",
        "export const CHAT_RESPONSE_QUESTION_TYPES",
        "export const CHAT_RESPONSE_ROUTES",
        "export const CHAT_JOB_RESPONSE_STATUSES",
        "export const PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "export const PRACTICE_GENERATION_STATUSES",
        "export const QUIZ_OPTION_KEYS",
        "export const QUIZ_REQUEST_ACTIONS",
        "export const QUIZ_REQUEST_INTENTS",
        "export const QUIZ_REQUEST_SOURCES",
        "export const QUIZ_QUESTION_TYPES",
        "export const QUIZ_DIFFICULTIES",
        "export const QUIZ_TARGET_MODULES",
        "export const NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS",
        "export const MODEL_SWITCHING_STATUSES",
        "export const LANGSMITH_HEALTH_STATUSES",
        "export const AI_WORKER_HEALTH_STATUSES",
        "export const LEARNING_CENTER_IMPORTANCE_LEVELS",
        "export const LEARNING_CENTER_EXAM_FREQUENCIES",
        "export const LEARNING_CENTER_STATUSES",
        "export const LEARNING_CENTER_TEST_STATUSES",
        "export const LEARNING_CENTER_NEXT_MOVE_ACTIONS",
        "export const LEARNING_CENTER_NEXT_MOVE_STATUSES",
        "export const LEARNING_CENTER_NEXT_MOVE_RECOMMENDED_ACTIONS",
        "export const LEARNING_CENTER_FACT_SOURCES",
        "export const KNOWLEDGE_MASTERY_LEVELS",
        "export const EMBEDDING_CHUNK_STATUSES",
        "export const LEARNING_EVENT_TYPES",
        "export type AiTaskTypeValue",
        "export type SourcePolicyValue",
        "export type AiTaskResultStatusValue",
        "export type UserStatusValue",
        "export type ChatResponseStatusValue",
        "export type ChatResponseQuestionTypeValue",
        "export type ChatResponseRouteValue",
        "export type ChatJobResponseStatusValue",
        "export type PracticeAttemptAnalysisStatusValue",
        "export type PracticeGenerationStatusValue",
        "export type QuizOptionKeyValue",
        "export type QuizRequestActionValue",
        "export type QuizRequestIntentValue",
        "export type QuizRequestSourceValue",
        "export type QuizQuestionTypeValue",
        "export type QuizDifficultyValue",
        "export type QuizTargetModuleValue",
        "export type NotebookKnowledgeCoverageLevelValue",
        "export type ModelSwitchingStatusValue",
        "export type LangSmithHealthStatusValue",
        "export type AiWorkerHealthStatusValue",
        "export type LearningCenterImportanceLevelValue",
        "export type LearningCenterExamFrequencyValue",
        "export type LearningCenterStatusValue",
        "export type LearningCenterTestStatusValue",
        "export type LearningCenterNextMoveActionValue",
        "export type LearningCenterNextMoveStatusValue",
        "export type LearningCenterNextMoveRecommendedActionValue",
        "export type LearningCenterFactSourceValue",
        "export type KnowledgeMasteryLevelValue",
        "export type EmbeddingChunkStatusValue",
        "export type LearningEventTypeValue",
        "export function aiTaskRoutingKey",
        "export function aiTaskAddress",
        "export function aiTaskExchange",
        "export interface PublicApiOperationMap",
        "export interface InternalApiOperationMap",
        "export type PublicApiRequestBody",
        "export type PublicApiResponseBody",
        "export type PublicApiErrorBody",
        "export type InternalApiRequestBody",
        "export type InternalApiResponseBody",
        "export function buildPublicApiPath",
        "export function buildPublicServiceApiPath",
        "export function buildInternalApiPath",
        "export function buildPublicApiRequest",
        "export function buildPublicServiceApiRequest",
        "export function buildInternalApiRequest",
        "export function createPublicApiClient",
        "export function createInternalApiClient",
        "export type ApiPathParamValue",
        "pathParameters",
        "queryParameters",
        "successStatuses",
        "deprecated",
        "adminGated",
        "successStatuses: PublicApiOperationMap[Id][\"successStatuses\"]",
        "successStatuses: InternalApiOperationMap[Id][\"successStatuses\"]",
        "successStatuses: operation.successStatuses as PublicApiOperationMap[Id][\"successStatuses\"]",
        "successStatuses: operation.successStatuses as InternalApiOperationMap[Id][\"successStatuses\"]",
        "validatePathParameters",
        "Object.entries(params).forEach(([key])",
        "Unknown path param ${key} for ${operationId}",
        "String(value).trim() === \"\"",
        "Object.entries(query).forEach(([key])",
        "Unknown query param ${key} for ${operationId}",
        "getUserProfile: {\n    method: \"GET\";\n    path: \"/users/{user_id}/profile\";\n    pathParams: { user_id: string };",
        "knowledgeMastery: {\n    method: \"GET\";\n    path: \"/users/{user_id}/knowledge/mastery\";\n    pathParams: { user_id: string };\n    query: { limit?: number; subject_id?: string };",
        "practiceRecommendations: {\n    method: \"GET\";\n    path: \"/users/{user_id}/practice/recommendations\";\n    pathParams: { user_id: string };\n    query: { limit?: number; subject_id?: string };",
        "modelHealth: {\n    method: \"GET\";\n    path: \"/settings/model/health\";\n    pathParams: Record<string, never>;\n    query: { chat_model?: string };",
        "langsmithHealth: {\n    method: \"GET\";\n    path: \"/settings/observability/langsmith/health\";",
        "notebookKnowledgeStatus: {\n    method: \"GET\";\n    path: \"/notebooks/{subject_id}/knowledge/status\";\n    pathParams: { subject_id: string };",
        "latestQuiz: {\n    method: \"GET\";\n    path: \"/users/{user_id}/quiz/latest\";\n    pathParams: { user_id: string };\n    query: { subject_id?: string };",
        "response: ContractTypes.NotebookKnowledgeStatus;",
        "error: ContractTypes.ErrorResponse;",
        "updateModelSettings: {\n    method: \"PUT\";\n    path: \"/settings/model\";",
        "request: ContractTypes.ModelConfigUpdateRequest;",
        "response: ContractTypes.ModelConfigResponse;",
        "searchAiWorkerPgvector: {\n    method: \"GET\";\n    path: \"/internal/ai/vector-search\";\n    pathParams: Record<string, never>;\n    query: { notebook_id: string; query: string; top_k?: number; user_id?: string };",
        "response: ContractTypes.RetrievalContext;",
        "startMasteryEvaluation: {\n    method: \"POST\";\n    path: \"/internal/conversation/mastery-evaluations\";",
        "request: ContractTypes.MasteryEvaluationRequest;",
        "response: ContractTypes.InternalAiJobResponse;",
        'chatSync: { method: "POST", path: "/chat/sync", pathParameters: [], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'knowledgeMastery: { method: "GET", path: "/users/{user_id}/knowledge/mastery", pathParameters: ["user_id"], queryParameters: ["limit", "subject_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'practiceRecommendations: { method: "GET", path: "/users/{user_id}/practice/recommendations", pathParameters: ["user_id"], queryParameters: ["limit", "subject_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'modelHealth: { method: "GET", path: "/settings/model/health", pathParameters: [], queryParameters: ["chat_model"], successStatuses: [200], deprecated: false, adminGated: false }',
        'langsmithHealth: { method: "GET", path: "/settings/observability/langsmith/health", pathParameters: [], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'latestQuiz: { method: "GET", path: "/users/{user_id}/quiz/latest", pathParameters: ["user_id"], queryParameters: ["subject_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'pollChatJob: { method: "POST", path: "/chat/jobs/{job_id}/poll", pathParameters: ["job_id"], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'uploadPdf: { method: "POST", path: "/upload", pathParameters: [], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'uploadUrls: { method: "POST", path: "/upload/urls", pathParameters: [], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'searchAiWorkerPgvector: { method: "GET", path: "/internal/ai/vector-search", pathParameters: [], queryParameters: ["notebook_id", "query", "top_k", "user_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'startMasteryEvaluation: { method: "POST", path: "/internal/conversation/mastery-evaluations", pathParameters: [], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'qaRequest: { address: "learning.ai/qa.request", routingKey: "qa.request" }',
        'QA: "qa"',
        'NOTEBOOK_ONLY: "notebook_only"',
        'COMPLETED: "completed"',
        'FAILED: "failed"',
        'ACTIVE: "active"',
        'PRACTICE_GENERATION: "practice_generation"',
        'PRACTICE: "practice"',
        'DEGRADED: "degraded"',
        'NEEDS_CLARIFICATION: "needs_clarification"',
        'A: "A"',
        'D: "D"',
        'GENERATE_PRACTICE_PACK: "generate_practice_pack"',
        'QUIZ_GENERATION: "quiz_generation"',
        'EXPLICIT_USER_INPUT: "explicit_user_input"',
        'SINGLE_CHOICE: "single_choice"',
        'ADAPTIVE: "adaptive"',
        'PRACTICE: "practice"',
        'QUEUED: "queued"',
        'DUPLICATE: "duplicate"',
        'EMPTY: "empty"',
        'AVAILABLE: "available"',
        'DEVELOPMENT: "development"',
        'OK: "ok"',
        'DISABLED: "disabled"',
        'SDK_UNAVAILABLE: "sdk_unavailable"',
        'MEDIUM: "medium"',
        'WEAK: "weak"',
        'TESTED: "tested"',
        'UNTESTED: "untested"',
        'REVIEW_WEAK: "review_weak"',
        'PRACTICE_LEARNING: "practice_learning"',
        'START_HIGH_VALUE: "start_high_value"',
        'NONE: "none"',
        'READY: "ready"',
        'INSUFFICIENT_EVIDENCE: "insufficient_evidence"',
        'NEXT_STEP_RECOMMENDED: "next_step_recommended"',
        'practiceGenerateResult: { address: "learning.ai/practice.generate.result", routingKey: "practice.generate.result" }',
        'masteryEvaluateResult: { address: "learning.ai/mastery.evaluate.result", routingKey: "mastery.evaluate.result" }',
    ):
        if marker not in text:
            raise AssertionError(f"{TS_RUNTIME_CONTRACTS.relative_to(ROOT)} missing generated runtime marker: {marker}")
    cjs_text = TS_RUNTIME_JS_CONTRACTS.read_text(encoding="utf-8")
    for marker in (
        "exports.PUBLIC_API_OPERATIONS = PUBLIC_API_OPERATIONS",
        "exports.AI_TASK_CHANNELS = AI_TASK_CHANNELS",
        "exports.AI_TASK_TYPES = AI_TASK_TYPES",
        "exports.SOURCE_POLICIES = SOURCE_POLICIES",
        "exports.AI_TASK_RESULT_STATUSES = AI_TASK_RESULT_STATUSES",
        "exports.USER_STATUSES = USER_STATUSES",
        "exports.CHAT_RESPONSE_STATUSES = CHAT_RESPONSE_STATUSES",
        "exports.CHAT_RESPONSE_QUESTION_TYPES = CHAT_RESPONSE_QUESTION_TYPES",
        "exports.CHAT_RESPONSE_ROUTES = CHAT_RESPONSE_ROUTES",
        "exports.CHAT_JOB_RESPONSE_STATUSES = CHAT_JOB_RESPONSE_STATUSES",
        "exports.PRACTICE_ATTEMPT_ANALYSIS_STATUSES = PRACTICE_ATTEMPT_ANALYSIS_STATUSES",
        "exports.PRACTICE_GENERATION_STATUSES = PRACTICE_GENERATION_STATUSES",
        "exports.QUIZ_OPTION_KEYS = QUIZ_OPTION_KEYS",
        "exports.QUIZ_REQUEST_ACTIONS = QUIZ_REQUEST_ACTIONS",
        "exports.QUIZ_REQUEST_INTENTS = QUIZ_REQUEST_INTENTS",
        "exports.QUIZ_REQUEST_SOURCES = QUIZ_REQUEST_SOURCES",
        "exports.QUIZ_QUESTION_TYPES = QUIZ_QUESTION_TYPES",
        "exports.QUIZ_DIFFICULTIES = QUIZ_DIFFICULTIES",
        "exports.QUIZ_TARGET_MODULES = QUIZ_TARGET_MODULES",
        "exports.NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS = NOTEBOOK_KNOWLEDGE_COVERAGE_LEVELS",
        "exports.MODEL_SWITCHING_STATUSES = MODEL_SWITCHING_STATUSES",
        "exports.LANGSMITH_HEALTH_STATUSES = LANGSMITH_HEALTH_STATUSES",
        "exports.AI_WORKER_HEALTH_STATUSES = AI_WORKER_HEALTH_STATUSES",
        "exports.LEARNING_CENTER_IMPORTANCE_LEVELS = LEARNING_CENTER_IMPORTANCE_LEVELS",
        "exports.LEARNING_CENTER_EXAM_FREQUENCIES = LEARNING_CENTER_EXAM_FREQUENCIES",
        "exports.LEARNING_CENTER_STATUSES = LEARNING_CENTER_STATUSES",
        "exports.LEARNING_CENTER_TEST_STATUSES = LEARNING_CENTER_TEST_STATUSES",
        "exports.LEARNING_CENTER_NEXT_MOVE_ACTIONS = LEARNING_CENTER_NEXT_MOVE_ACTIONS",
        "exports.LEARNING_CENTER_NEXT_MOVE_STATUSES = LEARNING_CENTER_NEXT_MOVE_STATUSES",
        "exports.LEARNING_CENTER_NEXT_MOVE_RECOMMENDED_ACTIONS = LEARNING_CENTER_NEXT_MOVE_RECOMMENDED_ACTIONS",
        "exports.LEARNING_CENTER_FACT_SOURCES = LEARNING_CENTER_FACT_SOURCES",
        "exports.KNOWLEDGE_MASTERY_LEVELS = KNOWLEDGE_MASTERY_LEVELS",
        "exports.EMBEDDING_CHUNK_STATUSES = EMBEDDING_CHUNK_STATUSES",
        "exports.LEARNING_EVENT_TYPES = LEARNING_EVENT_TYPES",
        "exports.aiTaskRoutingKey = aiTaskRoutingKey",
        "exports.aiTaskAddress = aiTaskAddress",
        "exports.aiTaskExchange = aiTaskExchange",
        "exports.buildPublicApiPath = buildPublicApiPath",
        "exports.buildPublicServiceApiPath = buildPublicServiceApiPath",
        "exports.buildInternalApiPath = buildInternalApiPath",
        "exports.buildPublicApiRequest = buildPublicApiRequest",
        "exports.buildPublicServiceApiRequest = buildPublicServiceApiRequest",
        "exports.buildInternalApiRequest = buildInternalApiRequest",
        "exports.createPublicApiClient = createPublicApiClient",
        "exports.createInternalApiClient = createInternalApiClient",
        "Object.entries(params).forEach(([key])",
        "Unknown path param ${key} for ${operationId}",
        "String(value).trim() === \"\"",
        "Object.entries(query).forEach(([key])",
        "Unknown query param ${key} for ${operationId}",
        "successStatuses: operation.successStatuses",
        'knowledgeMastery: { method: "GET", path: "/users/{user_id}/knowledge/mastery", pathParameters: ["user_id"], queryParameters: ["limit", "subject_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'practiceRecommendations: { method: "GET", path: "/users/{user_id}/practice/recommendations", pathParameters: ["user_id"], queryParameters: ["limit", "subject_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'modelHealth: { method: "GET", path: "/settings/model/health", pathParameters: [], queryParameters: ["chat_model"], successStatuses: [200], deprecated: false, adminGated: false }',
        'langsmithHealth: { method: "GET", path: "/settings/observability/langsmith/health", pathParameters: [], queryParameters: [], successStatuses: [200], deprecated: false, adminGated: false }',
        'latestQuiz: { method: "GET", path: "/users/{user_id}/quiz/latest", pathParameters: ["user_id"], queryParameters: ["subject_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'searchAiWorkerPgvector: { method: "GET", path: "/internal/ai/vector-search", pathParameters: [], queryParameters: ["notebook_id", "query", "top_k", "user_id"], successStatuses: [200], deprecated: false, adminGated: false }',
        'qaRequest: { address: "learning.ai/qa.request", routingKey: "qa.request" }',
        'QA: "qa"',
        'NOTEBOOK_ONLY: "notebook_only"',
        'COMPLETED: "completed"',
    ):
        if marker not in cjs_text:
            raise AssertionError(f"{TS_RUNTIME_JS_CONTRACTS.relative_to(ROOT)} missing generated runtime marker: {marker}")
    contract_text = TS_GENERATED_CONTRACTS.read_text(encoding="utf-8")
    for marker in (
        "export interface NotebookKnowledgeStatus",
        "export interface PracticeGenerationStatus",
        "export interface QuizOption",
        "export interface QuizItem",
        "export interface AiQuizOption",
        "export interface AiQuizItem",
        "export interface SessionMemory",
        "export interface MasteryScoreBreakdown",
        "export interface MasteryEvaluationResult",
        "export interface QuizRequestResolution",
        "export interface QuizClarificationPanel",
        "export interface QuizRecommendedOption",
        'status?: "completed" | "failed" | "degraded" | "needs_clarification";',
        'status: "disabled" | "missing_api_key" | "sdk_unavailable";',
        'facts_source?: "graph" | "legacy_fallback";',
        'mastery_level: "mastered" | "learning" | "weak";',
        'key?: "A" | "B" | "C" | "D";',
        'key: "A" | "B" | "C" | "D";',
        'correct_option?: "A" | "B" | "C" | "D";',
        'correct_option: "A" | "B" | "C" | "D";',
        "quiz_items: AiQuizItem[];",
        "options: AiQuizOption[];",
        "quiz_items?: QuizItem[] | null;",
        "quiz_item: QuizItem;",
        "memory: Memory;",
        "session_memory?: SessionMemory | null;",
        "mastery_evaluation?: MasteryEvaluationResult | null;",
        "option_rationales: Record<string, string>;",
        'answer_type: "mcq" | "blank" | "short_answer";',
        'mastery_level: "mastered" | "learning" | "weak";',
        'action?: "generate_practice_pack" | "clarify_quiz_request" | "continue_practice" | "normal_qa";',
        "quiz_request?: QuizRequestResolution | null;",
        "quiz_clarification?: QuizClarificationPanel | null;",
        "generation_status?: PracticeGenerationStatus;",
        "generation_status?: InternalPracticeGenerationStatus;",
        "chapter_count?: number;",
        "personal_ready?: boolean;",
        "personal_url_count?: number;",
        "suggested_actions?: string[];",
        "export interface LegacyRegisterRequest {\n  code?: string;",
        "export interface WechatMiniLogoutRequest {\n  refresh_token?: string | null;",
    ):
        if marker not in contract_text:
            raise AssertionError(f"{TS_GENERATED_CONTRACTS.relative_to(ROOT)} missing generated contract marker: {marker}")
    py_contract_text = PY_GENERATED_CONTRACTS.read_text(encoding="utf-8")
    for marker in (
        "class AiQuizOption(TypedDict, total=False):",
        "class AiQuizItem(TypedDict, total=False):",
        'key: Required[Literal["A", "B", "C", "D"]]',
        "text: Required[str]",
        "question: Required[str]",
        "options: Required[list[AiQuizOption]]",
        'correct_option: Required[Literal["A", "B", "C", "D"]]',
        "quiz_items: Required[list[AiQuizItem]]",
    ):
        if marker not in py_contract_text:
            raise AssertionError(f"{PY_GENERATED_CONTRACTS.relative_to(ROOT)} missing generated contract marker: {marker}")
    for frontend_path in (
        ROOT / "frontend" / "lib" / "api.ts",
        ROOT / "frontend-weapp" / "src" / "services" / "api.ts",
    ):
        frontend_text = frontend_path.read_text(encoding="utf-8")
        for marker in (
            "PublicApiErrorBody",
            "PublicApiOperationId",
            "PublicApiErrorPayload",
            "fetchLangSmithHealth",
            'publicApiClient.request("langsmithHealth")',
        ):
            if marker not in frontend_text:
                raise AssertionError(f"{frontend_path.relative_to(ROOT)} missing generated error contract marker: {marker}")
        reason_marker = "payload?.reason" if "frontend/lib/api.ts" in str(frontend_path) else "payload.reason"
        code_marker = "payload?.code" if "frontend/lib/api.ts" in str(frontend_path) else "payload.code"
        for marker in (reason_marker, code_marker):
            if marker not in frontend_text:
                raise AssertionError(f"{frontend_path.relative_to(ROOT)} missing generated error contract marker: {marker}")
    for frontend_test_path in (
        ROOT / "frontend" / "scripts" / "test-api-cutover.cjs",
        ROOT / "frontend-weapp" / "scripts" / "test-api-cutover.cjs",
        ROOT / "frontend" / "scripts" / "smoke-api-java.cjs",
        ROOT / "frontend-weapp" / "scripts" / "smoke-api-java.cjs",
    ):
        frontend_test_text = frontend_test_path.read_text(encoding="utf-8")
        for marker in (
            "fetchLangSmithHealth",
            "langsmithHealth",
            "has_api_key",
        ):
            if marker not in frontend_test_text:
                raise AssertionError(f"{frontend_test_path.relative_to(ROOT)} missing LangSmith cutover marker: {marker}")
    for frontend_cutover_test_path in (
        ROOT / "frontend" / "scripts" / "test-api-cutover.cjs",
        ROOT / "frontend-weapp" / "scripts" / "test-api-cutover.cjs",
    ):
        frontend_cutover_text = frontend_cutover_test_path.read_text(encoding="utf-8")
        if "Missing path param user_id for latestQuiz" not in frontend_cutover_text:
            raise AssertionError(
                f"{frontend_cutover_test_path.relative_to(ROOT)} missing blank generated path-param rejection marker"
            )
        for marker in (
            "internalClientCalls[0].successStatuses",
        ):
            if marker not in frontend_cutover_text:
                raise AssertionError(
                    f"{frontend_cutover_test_path.relative_to(ROOT)} missing generated success-status client marker: {marker}"
                )
    for frontend_public_service_test_path in (
        ROOT / "frontend" / "scripts" / "test-api-cutover.cjs",
        ROOT / "frontend-weapp" / "scripts" / "test-api-cutover.cjs",
        ROOT / "frontend" / "scripts" / "test-chat-sse.cjs",
        ROOT / "frontend-weapp" / "scripts" / "test-chat-stream-integration.cjs",
        ROOT / "frontend" / "scripts" / "test-chat-proxy-route.cjs",
        ROOT / "frontend" / "scripts" / "smoke-api-java.cjs",
        ROOT / "frontend-weapp" / "scripts" / "smoke-api-java.cjs",
    ):
        frontend_public_service_text = frontend_public_service_test_path.read_text(encoding="utf-8")
        if "buildPublicServiceApiRequest" not in frontend_public_service_text:
            raise AssertionError(
                f"{frontend_public_service_test_path.relative_to(ROOT)} missing generated public service path helper marker"
            )
    for frontend_chat_status_path in (
        ROOT / "frontend" / "lib" / "api.ts",
        ROOT / "frontend-weapp" / "src" / "services" / "chat-stream.ts",
        ROOT / "frontend" / "scripts" / "test-chat-sse.cjs",
        ROOT / "frontend-weapp" / "scripts" / "test-chat-stream-integration.cjs",
    ):
        frontend_chat_status_text = frontend_chat_status_path.read_text(encoding="utf-8")
        for marker in (
            "Unexpected response status",
            "chat_stream_status_contract_violation",
            "chat_job_http_status_contract_violation",
        ):
            if marker not in frontend_chat_status_text:
                raise AssertionError(
                    f"{frontend_chat_status_path.relative_to(ROOT)} missing chat success-status contract marker: {marker}"
                )


def assert_java_runtime_contract_constants() -> None:
    if not JAVA_GENERATED_CONTRACTS.exists():
        raise AssertionError(f"missing generated Java contract constants: {JAVA_GENERATED_CONTRACTS.relative_to(ROOT)}")
    text = JAVA_GENERATED_CONTRACTS.read_text(encoding="utf-8")
    for marker in (
        "public record ApiOperation(",
        "List<String> pathParameters",
        "List<String> queryParameters",
        "List<Integer> successStatuses",
        "public record ApiRequest(",
        "Object body,",
        "List<Integer> successStatuses",
        "public static boolean isExpectedSuccessStatus(ApiOperation operation, int statusCode)",
        "operation.successStatuses().contains(statusCode)",
        "public static boolean isExpectedSuccessStatus(ApiRequest request, int statusCode)",
        "request.successStatuses().contains(statusCode)",
        "validatePathParameters(operation, params)",
        "validateQueryParameters(operation, query)",
        "Unknown path param ",
        "if (!allowed.contains(entry.getKey()))",
        "value == null || String.valueOf(value).isBlank()",
        "Unknown query param ",
        "public record AiTaskChannel(String name, String address, String routingKey)",
        "public static String aiTaskRoutingKey(AiTaskChannel channel)",
        "public static String aiTaskAddress(AiTaskChannel channel)",
        "public static String aiTaskExchange(AiTaskChannel channel)",
        "public static String buildPath(ApiOperation operation",
        "public static ApiRequest buildRequest(ApiOperation operation",
        "return new ApiRequest(operation.id(), operation.method(), buildPath(operation, params, query), body, operation.successStatuses());",
        "public static final class PublicApiOperations",
        "public static final class InternalApiOperations",
        "public static final class AiTaskChannels",
        "public static final class AiTaskTypes",
        "public static final class SourcePolicies",
        "public static final class AiTaskResultStatuses",
        "public static final class InternalAiJobResponseStatuses",
        "public static final class UserStatuses",
        "public static final class ChatResponseStatuses",
        "public static final class ChatResponseQuestionTypes",
        "public static final class ChatResponseRoutes",
        "public static final class ChatJobResponseStatuses",
        "public static final class PracticeAttemptAnalysisStatuses",
        "public static final class PracticeGenerationStatuses",
        "public static final class QuizOptionKeys",
        "public static final class QuizRequestActions",
        "public static final class QuizRequestIntents",
        "public static final class QuizRequestSources",
        "public static final class QuizQuestionTypes",
        "public static final class QuizDifficulties",
        "public static final class QuizTargetModules",
        "public static final class NotebookKnowledgeCoverageLevels",
        "public static final class ModelSwitchingStatuses",
        "public static final class LangSmithHealthStatuses",
        "public static final class AiWorkerHealthStatuses",
        "public static final class LearningCenterImportanceLevels",
        "public static final class LearningCenterExamFrequencies",
        "public static final class LearningCenterStatuses",
        "public static final class LearningCenterTestStatuses",
        "public static final class LearningCenterNextMoveActions",
        "public static final class LearningCenterNextMoveStatuses",
        "public static final class LearningCenterNextMoveRecommendedActions",
        "public static final class LearningCenterFactSources",
        "public static final class KnowledgeMasteryLevels",
        "public static final class EmbeddingChunkStatuses",
        "public static final class LearningEventTypes",
        "public static final List<ApiOperation> ALL = List.of(",
        "public static final Map<String, ApiOperation> BY_ID = Map.ofEntries(",
        "public static ApiOperation byId(String id)",
        "public static final List<AiTaskChannel> ALL = List.of(",
        "public static final Map<String, AiTaskChannel> BY_NAME = Map.ofEntries(",
        "public static AiTaskChannel byName(String name)",
        'Map.entry("chatSync", CHAT_SYNC)',
        'Map.entry("qaResult", QA_RESULT)',
        '@JsonProperty("code") String code,',
        "public static final class PracticeGenerationStatus",
        "public static final class InternalPracticeGenerationStatus",
        "public static final class AiQuizOption",
        "public static final class AiQuizItem",
        '@JsonProperty("options") List<AiQuizOption> options',
        '@JsonProperty("quiz_items") List<AiQuizItem> quizItems,',
        "public static final class QuizItem",
        "public static final class InternalQuizItem",
        "public static final class QuizRequestResolution",
        "public static final class InternalQuizRequestResolution",
        "public static final class QuizClarificationPanel",
        "public static final class InternalQuizClarificationPanel",
        "@JsonCreator",
        "@JsonAnyGetter",
        "@JsonAnySetter",
        "private final Map<String, Object> additionalProperties = new LinkedHashMap<>();",
        "public Map<String, Object> additionalProperties()",
        "public void putAdditionalProperty(String key, Object value)",
        '@JsonProperty("quiz_items") List<QuizItem> quizItems,',
        '@JsonProperty("items") List<InternalQuizItem> items,',
        '@JsonProperty("quiz_request") QuizRequestResolution quizRequest,',
        '@JsonProperty("quiz_request") InternalQuizRequestResolution quizRequest,',
        '@JsonProperty("generation_status") PracticeGenerationStatus generationStatus,',
        '@JsonProperty("generation_status") InternalPracticeGenerationStatus generationStatus,',
        'GET_MODEL_SETTINGS = new ApiOperation("getModelSettings", "GET", "/settings/model", List.of(), List.of(), List.of(200))',
        'MODEL_HEALTH = new ApiOperation("modelHealth", "GET", "/settings/model/health", List.of(), List.of("chat_model"), List.of(200))',
        'LANGSMITH_HEALTH = new ApiOperation("langsmithHealth", "GET", "/settings/observability/langsmith/health", List.of(), List.of(), List.of(200))',
        'LATEST_QUIZ = new ApiOperation("latestQuiz", "GET", "/users/{user_id}/quiz/latest", List.of("user_id"), List.of("subject_id"), List.of(200))',
        'PRACTICE_RECOMMENDATIONS = new ApiOperation("practiceRecommendations", "GET", "/users/{user_id}/practice/recommendations", List.of("user_id"), List.of("limit", "subject_id"), List.of(200))',
        'SEARCH_AI_WORKER_PGVECTOR = new ApiOperation("searchAiWorkerPgvector", "GET", "/internal/ai/vector-search", List.of(), List.of("notebook_id", "query", "top_k", "user_id"), List.of(200))',
        'START_MASTERY_EVALUATION = new ApiOperation("startMasteryEvaluation", "POST", "/internal/conversation/mastery-evaluations", List.of(), List.of(), List.of(200))',
        'APPEND_LEARNING_EVENTS = new ApiOperation("appendLearningEvents", "POST", "/internal/mastery/events", List.of(), List.of(), List.of(202))',
        'PERSIST_GENERATED_PRACTICE_PACK = new ApiOperation("persistGeneratedPracticePack", "POST", "/internal/practice/generated-packs", List.of(), List.of(), List.of(200))',
        'QA_REQUEST = new AiTaskChannel("qaRequest", "learning.ai/qa.request", "qa.request")',
        'MASTERY_EVALUATE_RESULT = new AiTaskChannel("masteryEvaluateResult", "learning.ai/mastery.evaluate.result", "mastery.evaluate.result")',
        'public static final String QA = "qa";',
        'public static final String NOTEBOOK_ONLY = "notebook_only";',
        'public static final String COMPLETED = "completed";',
        'public static final String PENDING = "pending";',
    ):
        if marker not in text:
            raise AssertionError(f"{JAVA_GENERATED_CONTRACTS.relative_to(ROOT)} missing generated runtime marker: {marker}")
    assert_repository_file_markers(
        "scripts/generate_contract_dtos.py",
        "JAVA_STRUCTURED_EXTENSIBLE_REFS",
        '"AiQuizItem"',
        '"AiQuizOption"',
        '"QuizItem"',
        '"InternalQuizItem"',
        '"QuizRequestResolution"',
        '"InternalQuizRequestResolution"',
        '"QuizClarificationPanel"',
        '"InternalQuizClarificationPanel"',
        "render_java_extensible_schema(name, components)",
        "def render_java_extensible_schema",
        "@JsonCreator",
        "@JsonAnyGetter",
        "@JsonAnySetter",
        "additionalProperties = new LinkedHashMap<>()",
        "@JsonProperty({json.dumps(wire_name, ensure_ascii=False)})",
        "public Map<String, Object> additionalProperties()",
        "public void putAdditionalProperty(String key, Object value)",
    )
    gateway_test = ROOT / "java-services" / "gateway-service" / "src" / "test" / "java" / "com" / "learningassistant" / "gateway" / "interfaces" / "api" / "GatewayProxyControllerTest.java"
    gateway_text = gateway_test.read_text(encoding="utf-8")
    for marker in (
        "Contracts.buildRequest(",
        "latestQuizRequest",
        "masteryRequest",
        "assertThat(masteryRequest.body()).isSameAs(masteryPayload)",
        "Contracts.PublicApiOperations.MODEL_HEALTH.queryParameters()",
        "Contracts.PublicApiOperations.LANGSMITH_HEALTH",
    ):
        if marker not in gateway_text:
            raise AssertionError(f"{gateway_test.relative_to(ROOT)} missing generated Java request helper marker: {marker}")


def main() -> int:
    public_api = load_yaml(CONTRACTS / "public-api.openapi.yaml")
    internal_api = load_yaml(CONTRACTS / "internal-api.openapi.yaml")
    asyncapi = load_yaml(CONTRACTS / "ai-tasks.asyncapi.yaml")

    if public_api.get("openapi") != "3.1.0":
        raise AssertionError("public-api must be OpenAPI 3.1.0")
    if internal_api.get("openapi") != "3.1.0":
        raise AssertionError("internal-api must be OpenAPI 3.1.0")
    if str(asyncapi.get("asyncapi")) != "3.0.0":
        raise AssertionError("ai-tasks must be AsyncAPI 3.0.0")

    assert_public_api(public_api)
    assert_internal_api(internal_api)
    assert_asyncapi(asyncapi)
    assert_ai_task_channel_runtime_inventory(asyncapi)
    assert_java_ai_result_status_guard(asyncapi)
    assert_shared_dto_sync(public_api, internal_api, asyncapi)
    assert_gateway_covers_public_api(public_api)
    assert_java_public_controller_compatibility(public_api)
    assert_internal_runtime_route_compatibility(internal_api)
    assert_java_public_service_surface()
    assert_ai_worker_internal_contract_surface()
    assert_typescript_runtime_contract_constants()
    assert_java_runtime_contract_constants()
    print("refactor contracts ok")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
