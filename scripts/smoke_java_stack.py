from __future__ import annotations

import argparse
import base64
import http.cookiejar
import json
import os
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib import error, parse, request

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from contracts.generated.python.runtime import (  # noqa: E402
    AI_TASK_TYPES,
    LANGSMITH_HEALTH_STATUSES,
    MODEL_SWITCHING_STATUSES,
    PRACTICE_ATTEMPT_ANALYSIS_STATUSES,
    SOURCE_POLICIES,
    ai_task_exchange,
    ai_task_routing_key,
    build_internal_api_request,
    build_public_api_request,
    build_public_service_api_request,
)


DEFAULT_API_BASE = "http://127.0.0.1:8100/api"
DEFAULT_CONVERSATION_INTERNAL_BASE = "http://127.0.0.1:8103"
DEFAULT_KNOWLEDGE_INTERNAL_BASE = "http://127.0.0.1:8102"
DEFAULT_PRACTICE_INTERNAL_BASE = "http://127.0.0.1:8104"
DEFAULT_MASTERY_INTERNAL_BASE = "http://127.0.0.1:8105"
DEFAULT_AI_WORKER_BASE = "http://127.0.0.1:8201"
DEFAULT_RABBITMQ_MANAGEMENT_BASE = "http://127.0.0.1:15672/api"
DEFAULT_GATEWAY_HEALTH_PATH = "/actuator/health"
DEFAULT_IDENTITY_INTERNAL_BASE = "http://127.0.0.1:8101"
DEFAULT_SETTINGS_INTERNAL_BASE = "http://127.0.0.1:8106"
DEFAULT_POSTGRES_CONTAINER = "learning-postgres"
DEFAULT_POSTGRES_DB = "learning_assistant"
DEFAULT_POSTGRES_USER = "learning_user"
FIXTURE_TEXT = (
    "HTTP 是应用层协议，采用请求响应模型。客户端发送请求，服务端返回状态码、响应头和响应体。"
    "这段文本用于 Java DDD 重构 smoke 测试，必须足够长以通过 knowledge-service URL ingest 的最小长度校验。"
)


class ContractPath(str):
    def __new__(
            cls,
            scope: str,
            operation_id: str,
            params: dict[str, Any] | None = None,
            query: dict[str, Any] | None = None,
    ) -> "ContractPath":
        builder = build_public_api_request if scope == "public" else build_internal_api_request
        api_request = builder(operation_id, params=params, query=query)
        value = str(api_request["path"])
        instance = str.__new__(cls, value)
        instance.scope = scope
        instance.operation_id = operation_id
        instance.params = dict(params or {})
        instance.query = dict(query or {})
        return instance

    def build_request(
            self,
            *,
            query: dict[str, Any] | None = None,
            body: Any = None,
    ) -> dict[str, object]:
        combined_query = dict(self.query)
        combined_query.update(query or {})
        builder = build_public_api_request if self.scope == "public" else build_internal_api_request
        return builder(self.operation_id, params=self.params, query=combined_query, body=body)


def public_path(operation_id: str, params: dict[str, Any] | None = None) -> str:
    return ContractPath("public", operation_id, params=params)


def service_public_path(operation_id: str, params: dict[str, Any] | None = None) -> str:
    return str(build_public_service_api_request(operation_id, params=params)["path"])


def internal_path(
        operation_id: str,
        params: dict[str, Any] | None = None,
        query: dict[str, Any] | None = None,
) -> str:
    return ContractPath("internal", operation_id, params=params, query=query)


@dataclass
class SmokeContext:
    api: "JsonClient"
    conversation_internal_base: str
    knowledge_internal_base: str
    practice_internal_base: str
    mastery_internal_base: str
    ai_worker_base: str
    rabbitmq_management_base: str
    rabbitmq_user: str
    rabbitmq_password: str
    postgres_container: str
    postgres_db: str
    postgres_user: str
    skip_expiration_smoke: bool
    user_id: str
    session_id: str
    subject_id: str = "data-structure"


class JsonClient:
    def __init__(self, base_url: str, *, basic_auth: tuple[str, str] | None = None) -> None:
        self.base_url = base_url.rstrip("/")
        self.basic_auth = basic_auth
        self.cookie_jar = http.cookiejar.CookieJar()
        self.opener = request.build_opener(request.HTTPCookieProcessor(self.cookie_jar))

    def get(
            self,
            path: str,
            *,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
    ) -> Any:
        return self.request("GET", path, query=query, headers=headers)

    def post(
            self,
            path: str,
            payload: dict[str, Any] | None = None,
            *,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
    ) -> Any:
        return self.request("POST", path, payload=payload, query=query, headers=headers)

    def post_text(
            self,
            path: str,
            payload: dict[str, Any] | None = None,
            *,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
    ) -> str:
        return self.request_text("POST", path, payload=payload, query=query, headers=headers)

    def put(
            self,
            path: str,
            payload: dict[str, Any] | None = None,
            *,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
    ) -> Any:
        return self.request("PUT", path, payload=payload, query=query, headers=headers)

    def delete(
            self,
            path: str,
            *,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
    ) -> Any:
        return self.request("DELETE", path, query=query, headers=headers)

    def request(
            self,
            method: str,
            path: str,
            *,
            payload: dict[str, Any] | None = None,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
            timeout: float = 10.0,
    ) -> Any:
        body = self.request_text(method, path, payload=payload, query=query, headers=headers, timeout=timeout)
        return json.loads(body) if body.strip() else {}

    def request_text(
            self,
            method: str,
            path: str,
            *,
            payload: dict[str, Any] | None = None,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
            timeout: float = 10.0,
    ) -> str:
        method, path, payload, query = self._apply_contract_request(method, path, payload, query)
        url = self._url(path, query=query)
        data = None if payload is None else json.dumps(payload, ensure_ascii=False).encode("utf-8")
        request_headers = {"Accept": "application/json"}
        request_headers.update(headers or {})
        if self.basic_auth is not None:
            raw = f"{self.basic_auth[0]}:{self.basic_auth[1]}".encode("utf-8")
            request_headers["Authorization"] = "Basic " + base64.b64encode(raw).decode("ascii")
        if data is not None:
            request_headers["Content-Type"] = "application/json"
        req = request.Request(url, data=data, headers=request_headers, method=method)
        try:
            with self.opener.open(req, timeout=timeout) as response:
                body = response.read().decode("utf-8")
        except Exception as exc:  # noqa: BLE001 - smoke output should include target URL
            raise AssertionError(f"{method} {url} failed: {exc}") from exc
        return body

    def request_error(
            self,
            method: str,
            path: str,
            *,
            payload: dict[str, Any] | None = None,
            query: dict[str, Any] | None = None,
            headers: dict[str, str] | None = None,
            timeout: float = 10.0,
    ) -> dict[str, Any]:
        method, path, payload, query = self._apply_contract_request(method, path, payload, query)
        url = self._url(path, query=query)
        data = None if payload is None else json.dumps(payload, ensure_ascii=False).encode("utf-8")
        request_headers = {"Accept": "application/json"}
        request_headers.update(headers or {})
        if self.basic_auth is not None:
            raw = f"{self.basic_auth[0]}:{self.basic_auth[1]}".encode("utf-8")
            request_headers["Authorization"] = "Basic " + base64.b64encode(raw).decode("ascii")
        if data is not None:
            request_headers["Content-Type"] = "application/json"
        req = request.Request(url, data=data, headers=request_headers, method=method)
        try:
            with self.opener.open(req, timeout=timeout) as response:
                body = response.read().decode("utf-8")
        except error.HTTPError as exc:
            body = exc.read().decode("utf-8")
            parsed = json.loads(body) if body.strip() else {}
            return {"status": exc.code, "body": body, "json": parsed}
        except Exception as exc:  # noqa: BLE001 - smoke output should include target URL
            raise AssertionError(f"{method} {url} did not return an HTTP error response: {exc}") from exc
        raise AssertionError(f"{method} {url} unexpectedly succeeded while an HTTP error was required: {body}")

    def _url(self, path: str, *, query: dict[str, Any] | None = None) -> str:
        normalized_path = path if path.startswith("/") else "/" + path
        url = self.base_url + normalized_path
        if query:
            url += "?" + parse.urlencode({key: value for key, value in query.items() if value is not None})
        return url

    def _apply_contract_request(
            self,
            method: str,
            path: str,
            payload: dict[str, Any] | None,
            query: dict[str, Any] | None,
    ) -> tuple[str, str, Any, None | dict[str, Any]]:
        if not isinstance(path, ContractPath):
            return method, path, payload, query
        api_request = path.build_request(query=query, body=payload)
        contract_method = str(api_request["method"]).upper()
        if method.upper() != contract_method:
            raise AssertionError(
                f"{path.scope} operation {path.operation_id} requires {contract_method}, got {method.upper()}"
            )
        return contract_method, str(api_request["path"]), api_request.get("body"), None


class FixtureHandler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:  # noqa: N802 - stdlib handler API
        if self.path != "/fixture":
            self.send_response(404)
            self.end_headers()
            return
        body = (
            "<html><head><title>HTTP Smoke Fixture</title></head><body>"
            f"<article>{FIXTURE_TEXT}</article>"
            "</body></html>"
        ).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, _format: str, *_args: Any) -> None:
        return


def main() -> int:
    parser = argparse.ArgumentParser(description="Smoke test the Java DDD + ai-worker parallel stack through the gateway.")
    parser.add_argument("--api-base", default=os.getenv("JAVA_STACK_API_BASE", DEFAULT_API_BASE))
    parser.add_argument("--identity-internal-base", default=os.getenv("IDENTITY_INTERNAL_BASE", DEFAULT_IDENTITY_INTERNAL_BASE))
    parser.add_argument("--conversation-internal-base", default=os.getenv("CONVERSATION_INTERNAL_BASE", DEFAULT_CONVERSATION_INTERNAL_BASE))
    parser.add_argument("--knowledge-internal-base", default=os.getenv("KNOWLEDGE_INTERNAL_BASE", DEFAULT_KNOWLEDGE_INTERNAL_BASE))
    parser.add_argument("--practice-internal-base", default=os.getenv("PRACTICE_INTERNAL_BASE", DEFAULT_PRACTICE_INTERNAL_BASE))
    parser.add_argument("--mastery-internal-base", default=os.getenv("MASTERY_INTERNAL_BASE", DEFAULT_MASTERY_INTERNAL_BASE))
    parser.add_argument("--settings-internal-base", default=os.getenv("SETTINGS_INTERNAL_BASE", DEFAULT_SETTINGS_INTERNAL_BASE))
    parser.add_argument("--ai-worker-base", default=os.getenv("AI_WORKER_INTERNAL_BASE", DEFAULT_AI_WORKER_BASE))
    parser.add_argument(
        "--rabbitmq-management-base",
        default=os.getenv("RABBITMQ_MANAGEMENT_BASE", DEFAULT_RABBITMQ_MANAGEMENT_BASE),
    )
    parser.add_argument("--rabbitmq-user", default=os.getenv("RABBITMQ_USER", "guest"))
    parser.add_argument("--rabbitmq-password", default=os.getenv("RABBITMQ_PASSWORD", "guest"))
    parser.add_argument(
        "--postgres-container",
        default=os.getenv("JAVA_STACK_POSTGRES_CONTAINER", DEFAULT_POSTGRES_CONTAINER),
    )
    parser.add_argument(
        "--postgres-db",
        default=os.getenv("JAVA_STACK_POSTGRES_DB", os.getenv("POSTGRES_DB", DEFAULT_POSTGRES_DB)),
    )
    parser.add_argument(
        "--postgres-user",
        default=os.getenv("JAVA_STACK_POSTGRES_USER", os.getenv("POSTGRES_USER", DEFAULT_POSTGRES_USER)),
    )
    parser.add_argument("--subject-id", default=os.getenv("JAVA_STACK_SMOKE_SUBJECT_ID", "data-structure"))
    parser.add_argument("--ingest-url", default=os.getenv("JAVA_STACK_SMOKE_INGEST_URL", ""))
    parser.add_argument("--fixture-host", default=os.getenv("JAVA_STACK_SMOKE_FIXTURE_HOST", "host.docker.internal"))
    parser.add_argument(
        "--gateway-health-path",
        default=os.getenv("JAVA_STACK_GATEWAY_HEALTH_PATH", DEFAULT_GATEWAY_HEALTH_PATH),
    )
    parser.add_argument(
        "--startup-timeout-seconds",
        type=float,
        default=float(os.getenv("JAVA_STACK_SMOKE_STARTUP_TIMEOUT_SECONDS", "90")),
    )
    parser.add_argument("--require-vector", action="store_true", default=_truthy(os.getenv("JAVA_STACK_SMOKE_REQUIRE_VECTOR", "")))
    parser.add_argument(
        "--skip-expiration-smoke",
        action="store_true",
        default=_truthy(os.getenv("JAVA_STACK_SKIP_EXPIRATION_SMOKE", "")),
        help="Skip the live pending-job expiration smoke that mutates the local PostgreSQL compose database.",
    )
    parser.add_argument(
        "--vector-timeout-seconds",
        type=float,
        default=float(os.getenv("JAVA_STACK_SMOKE_VECTOR_TIMEOUT_SECONDS", "90")),
    )
    parser.add_argument("--skip-ingest", action="store_true")
    parser.add_argument("--skip-practice", action="store_true")
    args = parser.parse_args()

    fixture_server: ThreadingHTTPServer | None = None
    fixture_url = args.ingest_url
    if not args.skip_ingest and not fixture_url:
        fixture_server = ThreadingHTTPServer(("0.0.0.0", 0), FixtureHandler)
        threading.Thread(target=fixture_server.serve_forever, daemon=True).start()
        fixture_url = f"http://{args.fixture_host}:{fixture_server.server_port}/fixture"

    try:
        wait_for_gateway_ready(args)
        ctx = register_user(args)
        ctx.subject_id = args.subject_id
        run_core_smoke(
            ctx,
            fixture_url=fixture_url,
            skip_ingest=args.skip_ingest,
            require_vector=args.require_vector,
            vector_timeout_seconds=args.vector_timeout_seconds,
        )
        run_mastery_trigger_smoke(ctx)
        run_settings_smoke(ctx)
        if not args.skip_practice:
            run_practice_smoke(ctx)
        run_session_smoke(ctx)
    finally:
        if fixture_server is not None:
            fixture_server.shutdown()

    print("java stack smoke ok")
    return 0


def wait_for_gateway_ready(args: argparse.Namespace) -> None:
    service_health_urls = {
        "gateway": build_gateway_health_url(args.api_base, args.gateway_health_path),
        "identity": build_service_health_url(args.identity_internal_base),
        "knowledge": build_service_health_url(args.knowledge_internal_base),
        "conversation": build_service_health_url(args.conversation_internal_base),
        "practice": build_service_health_url(args.practice_internal_base),
        "mastery": build_service_health_url(args.mastery_internal_base),
        "settings": build_service_health_url(args.settings_internal_base),
        "ai-worker": build_base_url(args.ai_worker_base, internal_path("getAiWorkerHealth")),
    }
    auth_probe_url = build_gateway_public_url(args.api_base, public_path("me"))
    deadline = time.time() + max(1.0, args.startup_timeout_seconds)
    last_error = ""
    while time.time() < deadline:
        unhealthy = []
        for service_name, health_url in service_health_urls.items():
            ok, detail = probe_http_2xx(health_url)
            if not ok:
                unhealthy.append(f"{service_name}: {detail}")
        if unhealthy:
            last_error = "; ".join(unhealthy)
            time.sleep(0.5)
            continue

        try:
            auth_probe_request = request.Request(auth_probe_url, headers={"Accept": "application/json"}, method="GET")
            with request.urlopen(auth_probe_request, timeout=2.0) as response:
                response.read(1024)
                if 200 <= response.status < 300:
                    return
                last_error = f"gateway auth probe HTTP {response.status}"
        except error.HTTPError as exc:
            exc.read()
            if exc.code == 401:
                return
            last_error = f"gateway auth probe HTTP {exc.code}"
        except Exception as exc:  # noqa: BLE001 - smoke readiness should surface the last startup error
            last_error = f"gateway auth probe not ready: {exc}"
        time.sleep(0.5)
    raise AssertionError(
        f"stack did not become ready at {service_health_urls} and {auth_probe_url} "
        f"within {args.startup_timeout_seconds:.1f}s: {last_error}"
    )


def probe_http_2xx(url: str) -> tuple[bool, str]:
    try:
        probe_request = request.Request(url, headers={"Accept": "application/json"}, method="GET")
        with request.urlopen(probe_request, timeout=2.0) as response:
            body = response.read(1024).decode("utf-8", errors="replace")
            if 200 <= response.status < 300:
                return True, "ok"
            return False, f"HTTP {response.status}: {body}"
    except error.HTTPError as exc:
        body = exc.read(1024).decode("utf-8", errors="replace")
        return False, f"HTTP {exc.code}: {body}"
    except Exception as exc:  # noqa: BLE001 - smoke readiness should surface the last startup error
        return False, str(exc)


def build_gateway_health_url(api_base: str, health_path: str) -> str:
    parsed = parse.urlsplit(api_base.rstrip("/"))
    base_path = parsed.path.rstrip("/")
    if base_path == "/api" or base_path.endswith("/api"):
        base_path = base_path[:-4]
    gateway_base = parse.urlunsplit((parsed.scheme, parsed.netloc, base_path, "", "")).rstrip("/")
    return gateway_base + "/" + health_path.lstrip("/")


def build_service_health_url(service_base: str) -> str:
    return build_base_url(service_base, DEFAULT_GATEWAY_HEALTH_PATH)


def build_gateway_public_url(api_base: str, public_api_path: str) -> str:
    return build_base_url(api_base, public_api_path)


def build_base_url(base_url: str, path: str) -> str:
    return base_url.rstrip("/") + "/" + str(path).lstrip("/")


def register_user(args: argparse.Namespace) -> SmokeContext:
    client = JsonClient(args.api_base)
    suffix = str(int(time.time() * 1000))
    assert_register_code_flow_and_cooldown(client, suffix)
    envelope = client.post(
        public_path("legacyRegister"),
        {
            "email": f"java-stack-smoke+{suffix}@example.com",
            "password": "SmokeTest123!",
            "display_name": "Java Stack Smoke",
        },
    )
    user = assert_mapping(envelope.get("user"), "auth register response must contain user")
    user_id = assert_text(user.get("id"), "auth user.id")
    me = client.get(public_path("me"))
    assert_equal(assert_mapping(me.get("user"), "auth me user").get("id"), user_id, "auth cookie session user")
    assert_bearer_refresh_and_logout(args.api_base, suffix)
    profile = client.get(public_path("getUserProfile", {"user_id": user_id}))
    assert_equal(profile.get("user_id"), user_id, "profile user_id")
    mismatched_profile = client.request_error("GET", public_path("getUserProfile", {"user_id": "smoke-profile-mismatch"}))
    assert_equal(mismatched_profile.get("status"), 403, "mismatched profile user status")
    mismatched_profile_body = assert_mapping(mismatched_profile.get("json"), "mismatched profile user error")
    assert_equal(mismatched_profile_body.get("reason"), "forbidden", "mismatched profile user reason")
    updated_profile = client.put(
        public_path("updateUserProfile", {"user_id": user_id}),
        {
            "display_name": "Java Stack Smoke Updated",
            "agent_style_name": "Smoke Coach",
            "agent_style_prompt": "Keep answers concise during smoke tests.",
            "onboarding_completed": True,
        },
    )
    assert_equal(updated_profile.get("agent_style_name"), "Smoke Coach", "profile agent_style_name")
    return SmokeContext(
        api=client,
        conversation_internal_base=args.conversation_internal_base.rstrip("/"),
        knowledge_internal_base=args.knowledge_internal_base.rstrip("/"),
        practice_internal_base=args.practice_internal_base.rstrip("/"),
        mastery_internal_base=args.mastery_internal_base.rstrip("/"),
        ai_worker_base=args.ai_worker_base.rstrip("/"),
        rabbitmq_management_base=args.rabbitmq_management_base.rstrip("/"),
        rabbitmq_user=args.rabbitmq_user,
        rabbitmq_password=args.rabbitmq_password,
        postgres_container=args.postgres_container,
        postgres_db=args.postgres_db,
        postgres_user=args.postgres_user,
        skip_expiration_smoke=args.skip_expiration_smoke,
        user_id=user_id,
        session_id="smoke-session-" + suffix,
    )


def register_auxiliary_user(api_base: str, label: str) -> tuple[JsonClient, str]:
    client = JsonClient(api_base)
    suffix = f"{label}-{int(time.time() * 1000)}"
    envelope = client.post(
        public_path("legacyRegister"),
        {
            "email": f"java-stack-smoke+{suffix}@example.com",
            "password": "SmokeTest123!",
            "display_name": f"Java Stack Smoke {label}",
        },
    )
    user = assert_mapping(envelope.get("user"), "auxiliary auth register response must contain user")
    return client, assert_text(user.get("id"), "auxiliary auth user.id")


def assert_register_code_flow_and_cooldown(client: JsonClient, suffix: str) -> None:
    email = f"java-stack-code+{suffix}@example.com"
    first = client.post(public_path("sendRegisterCode"), {"email": email})
    first_resend_after = int(field(first, "resend_after_seconds", "resendAfterSeconds") or 0)
    first_retry_after = int(field(first, "retry_after_seconds", "retryAfterSeconds") or 0)
    if first_resend_after <= 0 or first_retry_after != first_resend_after:
        raise AssertionError(f"register code first cooldown must be positive and mirrored: {first}")
    retry = client.post(public_path("sendRegisterCode"), {"email": email})
    retry_resend_after = int(field(retry, "resend_after_seconds", "resendAfterSeconds") or 0)
    retry_retry_after = int(field(retry, "retry_after_seconds", "retryAfterSeconds") or 0)
    if retry_resend_after <= 0 or retry_resend_after > first_resend_after or retry_retry_after != retry_resend_after:
        raise AssertionError(f"register code retry must return remaining cooldown seconds: {retry}")
    completed = client.post(
        public_path("completeRegister"),
        {
            "email": email,
            "code": "123456",
            "password": "SmokeTest123!",
            "display_name": "Java Stack Code Smoke",
        },
    )
    code_user = assert_mapping(completed.get("user"), "code register response must contain user")
    code_user_id = assert_text(code_user.get("id"), "code register user.id")
    me = client.get(public_path("me"))
    assert_equal(
        assert_mapping(me.get("user"), "code register me user").get("id"),
        code_user_id,
        "code register cookie session user",
    )


def assert_bearer_refresh_and_logout(api_base: str, suffix: str) -> None:
    refresh_client = JsonClient(api_base)
    login = refresh_client.post(
        public_path("wechatMiniLogin"),
        {
            "code": f"smoke-bearer-refresh-{suffix}",
            "display_name": "Bearer Refresh Smoke",
        },
    )
    user = assert_mapping(login.get("user"), "bearer refresh login user")
    user_id = assert_text(user.get("id"), "bearer refresh user")
    access_token = assert_text(login.get("access_token"), "bearer refresh access_token")
    refresh_token = assert_text(login.get("refresh_token"), "bearer refresh refresh_token")
    bearer_me = refresh_client.get(public_path("me"), headers={"Authorization": f"Bearer {access_token}"})
    assert_equal(
        assert_mapping(bearer_me.get("user"), "bearer access me user").get("id"),
        user_id,
        "bearer access me user",
    )
    refreshed = refresh_client.post(
        public_path("refresh"),
        headers={"Authorization": f"Bearer {refresh_token}"},
    )
    assert_equal(
        assert_mapping(refreshed.get("user"), "bearer refresh response user").get("id"),
        user_id,
        "bearer refresh user",
    )
    refreshed_me = refresh_client.get(public_path("me"))
    assert_equal(
        assert_mapping(refreshed_me.get("user"), "bearer refresh cookie me user").get("id"),
        user_id,
        "bearer refresh cookie session user",
    )

    logout_client = JsonClient(api_base)
    logout_login = logout_client.post(
        public_path("wechatMiniLogin"),
        {
            "code": f"smoke-bearer-logout-{suffix}",
            "display_name": "Bearer Logout Smoke",
        },
    )
    logout_refresh_token = assert_text(logout_login.get("refresh_token"), "bearer logout refresh_token")
    logout = logout_client.post(
        public_path("logout"),
        headers={"Authorization": f"Bearer {logout_refresh_token}"},
    )
    assert_equal(logout.get("message"), "已退出登录", "bearer logout message")
    reused = logout_client.request_error(
        "POST",
        public_path("wechatMiniRefresh"),
        payload={"refresh_token": logout_refresh_token},
    )
    assert_equal(reused.get("status"), 401, "bearer logout revoked refresh status")


def run_core_smoke(
        ctx: SmokeContext,
        *,
        fixture_url: str,
        skip_ingest: bool,
        require_vector: bool,
        vector_timeout_seconds: float,
) -> None:
    notebooks = ctx.api.get(public_path("listNotebooks"))
    if not isinstance(notebooks, list) or not notebooks:
        raise AssertionError("/notebooks must return a non-empty list")
    if not any(isinstance(item, dict) and item.get("id") == ctx.subject_id for item in notebooks):
        raise AssertionError(f"/notebooks must include the default notebook {ctx.subject_id}: {notebooks}")
    legacy_subjects = ctx.api.get(public_path("listSubjects"))
    if not isinstance(legacy_subjects, list) or not any(
            isinstance(item, dict) and item.get("id") == ctx.subject_id for item in legacy_subjects
    ):
        raise AssertionError(f"/subjects legacy alias must include the default notebook {ctx.subject_id}: {legacy_subjects}")
    system_notebook_update = ctx.api.request_error(
        "PUT",
        public_path("updateNotebook", {"subject_id": ctx.subject_id}),
        payload={"name": "Smoke Mutated System Notebook", "icon": "book", "description": "System notebooks must stay immutable."},
    )
    assert_admin_gated_public_error(system_notebook_update, "system notebook update")
    assert_equal(
        assert_mapping(system_notebook_update.get("json"), "system notebook update error").get("reason"),
        "forbidden",
        "system notebook update reason",
    )
    system_notebook_delete = ctx.api.request_error(
        "DELETE",
        public_path("deleteNotebook", {"subject_id": ctx.subject_id}),
    )
    assert_admin_gated_public_error(system_notebook_delete, "system notebook delete")
    public_notebook_create = ctx.api.request_error(
        "POST",
        public_path("createNotebook"),
        payload={
            "name": "Smoke Empty Notebook",
            "icon": "book",
            "description": "Public notebook creation must be admin-gated.",
        },
    )
    assert_admin_gated_public_error(public_notebook_create, "public notebook create")
    public_notebook_update = ctx.api.request_error(
        "PUT",
        public_path("updateNotebook", {"subject_id": ctx.subject_id}),
        payload={
            "name": "Smoke Updated Notebook",
            "icon": "book-open",
            "description": "Public notebook update must be admin-gated.",
        },
    )
    assert_admin_gated_public_error(public_notebook_update, "public notebook update")
    public_notebook_generate = ctx.api.request_error(
        "POST",
        public_path("generateNotebookKnowledgeBase", {"subject_id": ctx.subject_id}),
    )
    assert_admin_gated_public_error(public_notebook_generate, "public notebook knowledge generation")
    if not skip_ingest:
        ingest = ctx.api.post(public_path("uploadUrls"), {"subject_id": ctx.subject_id, "urls": [fixture_url]})
        if int(ingest.get("total_chunks") or 0) <= 0:
            raise AssertionError(f"URL ingest did not create chunks: {ingest}")
        status = ctx.api.get(public_path("notebookKnowledgeStatus", {"subject_id": ctx.subject_id}))
        if int(field(status, "doc_count", "docCount") or 0) <= 0:
            raise AssertionError(f"knowledge status did not expose visible chunks: {status}")
        backlog = JsonClient(ctx.knowledge_internal_base).get(
            internal_path("listKnowledgeEmbeddingBacklog"),
            query={"notebook_id": ctx.subject_id, "limit": 5},
        )
        if not isinstance(backlog.get("chunks"), list):
            raise AssertionError(f"embedding backlog response malformed: {backlog}")

    ai_health = JsonClient(ctx.ai_worker_base).get(internal_path("getAiWorkerHealth"))
    assert_ai_worker_health(ai_health, require_vector=require_vector)
    if require_vector:
        if ai_health.get("embedding_model_ready") is False:
            raise AssertionError(f"require-vector smoke needs embedding config ready: {ai_health}")
        if not skip_ingest:
            wait_for_embedding_ready(ctx, timeout_seconds=vector_timeout_seconds)
        assert_pgvector_retrieval(ctx)

    other_client, other_user_id = register_auxiliary_user(ctx.api.base_url, "notebook-isolation")
    other_notebooks = other_client.get(public_path("listNotebooks"))
    if not isinstance(other_notebooks, list):
        raise AssertionError(f"other user's /notebooks response must be a list: {other_notebooks}")
    assert_text(other_user_id, "auxiliary notebook isolation user")

    simple = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "1+1等于几",
            "allow_web": False,
            "client_request_id": "smoke-simple",
        },
    )
    assert_equal(simple.get("status"), "completed", "simple fact status")
    assert_equal(str(simple.get("final_answer")), "2", "simple fact answer")

    spoofed_header_simple = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "1+1等于几",
            "allow_web": False,
            "client_request_id": "smoke-spoofed-auth-header",
        },
        headers={"X-Authenticated-User-ID": "spoofed-user"},
    )
    assert_equal(spoofed_header_simple.get("status"), "completed", "spoofed auth header simple fact status")
    assert_equal(str(spoofed_header_simple.get("final_answer")), "2", "spoofed auth header simple fact answer")

    mismatched_user = ctx.api.request_error(
        "POST",
        public_path("chatSync"),
        payload={
            "user_id": "spoofed-user",
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "1+1等于几",
            "allow_web": False,
            "client_request_id": "smoke-user-mismatch",
        },
    )
    assert_equal(mismatched_user.get("status"), 403, "mismatched chat user status")
    mismatched_user_body = assert_mapping(mismatched_user.get("json"), "mismatched chat user error")
    assert_equal(mismatched_user_body.get("reason"), "user_mismatch", "mismatched chat user reason")

    fresh_without_web = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "今年 HTTP 最新版本是什么？",
            "allow_web": False,
            "client_request_id": "smoke-fresh-no-web",
        },
    )
    assert_equal(fresh_without_web.get("status"), "completed", "fresh no-web status")
    assert_equal(fresh_without_web.get("question_type"), "realtime_or_fresh", "fresh no-web question_type")
    assert_equal(fresh_without_web.get("route"), "limited", "fresh no-web route")
    if _bool_value(fresh_without_web.get("web_search_attempted")) or _bool_value(fresh_without_web.get("web_search_used")):
        raise AssertionError(f"fresh no-web response must not use web search: {fresh_without_web}")
    if "没有启用联网搜索" not in str(fresh_without_web.get("final_answer") or ""):
        raise AssertionError(f"fresh no-web response must explain the web boundary: {fresh_without_web}")

    notebook_only_fresh = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "今天 HTTP 最新版本是什么？",
            "allow_web": True,
            "client_request_id": "smoke-notebook-only-fresh",
        },
        headers={"X-Source-Policy": "notebook_only"},
    )
    assert_equal(notebook_only_fresh.get("status"), "completed", "notebook-only fresh status")
    assert_equal(notebook_only_fresh.get("question_type"), "realtime_or_fresh", "notebook-only fresh question_type")
    assert_equal(notebook_only_fresh.get("route"), "limited", "notebook-only fresh route")
    if notebook_only_fresh.get("job_id"):
        raise AssertionError(f"notebook-only fresh response must not create an AI job: {notebook_only_fresh}")
    if _bool_value(notebook_only_fresh.get("web_search_attempted")) or _bool_value(notebook_only_fresh.get("web_search_used")):
        raise AssertionError(f"notebook-only source policy must disable web search even when allow_web=true: {notebook_only_fresh}")

    notebook_only_insufficient = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": "smoke-empty-notebook-only",
            "question": "只根据 notebook 解释这个 smoke 专用概念",
            "allow_web": True,
            "client_request_id": "smoke-notebook-only-insufficient",
        },
        headers={"X-Source-Policy": "notebook_only"},
    )
    if notebook_only_insufficient.get("status") == "pending":
        notebook_only_job_id = assert_text(
            notebook_only_insufficient.get("job_id"),
            "notebook-only insufficient job_id",
        )
        if "retry_after_ms" not in notebook_only_insufficient:
            raise AssertionError(
                f"notebook-only insufficient pending response must include retry_after_ms: {notebook_only_insufficient}"
            )
        notebook_only_completed = poll_job_until_completed(ctx, notebook_only_job_id, timeout_seconds=60.0)
        notebook_only_response = assert_mapping(
            notebook_only_completed.get("response"),
            "notebook-only insufficient poll response",
        )
    elif notebook_only_insufficient.get("status") == "completed":
        notebook_only_response = notebook_only_insufficient
    else:
        raise AssertionError(
            f"notebook-only insufficient response must be pending or completed: {notebook_only_insufficient}"
        )
    assert_equal(notebook_only_response.get("status"), "completed", "notebook-only insufficient status")
    assert_equal(notebook_only_response.get("source_usage"), "notebook_only", "notebook-only insufficient source_usage")
    if "资料不足" not in str(notebook_only_response.get("final_answer") or ""):
        raise AssertionError(f"notebook-only insufficient response must explain missing evidence: {notebook_only_response}")
    if _bool_value(notebook_only_response.get("web_search_attempted")) or _bool_value(notebook_only_response.get("web_search_used")):
        raise AssertionError(f"notebook-only insufficient response must not use web search: {notebook_only_response}")

    failed_poll = force_failed_fresh_chat(ctx)
    failed_error = assert_mapping(failed_poll.get("error"), "forced failed poll error")
    failed_code = str(failed_error.get("code") or "")
    if failed_code not in {"smoke_forced_ai_failure", "workflow_error", "model_unavailable", "timeout"}:
        raise AssertionError(f"forced failed poll error code was not a structured AI failure: {failed_error}")

    meta_tool_usage = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "上一轮回答 1+1 时有没有联网搜索？",
            "allow_web": False,
            "client_request_id": "smoke-meta-tool-usage",
        },
    )
    assert_equal(meta_tool_usage.get("status"), "completed", "meta tool usage status")
    assert_equal(meta_tool_usage.get("question_type"), "meta_tool_usage", "meta tool usage question_type")
    assert_equal(meta_tool_usage.get("route"), "meta", "meta tool usage route")
    if meta_tool_usage.get("job_id"):
        raise AssertionError(f"meta tool usage must not create an AI job: {meta_tool_usage}")
    if _bool_value(meta_tool_usage.get("web_search_attempted")) or _bool_value(meta_tool_usage.get("web_search_used")):
        raise AssertionError(f"meta tool usage must not perform a new web search: {meta_tool_usage}")

    force_completed_internal_trace_chat(ctx, other_user_id)

    practice_generation = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "给我出一道 1+1 的栈练习题",
            "allow_web": False,
            "client_request_id": "smoke-chat-practice-generation",
        },
    )
    assert_equal(practice_generation.get("question_type"), "practice_generation", "chat practice generation question_type")
    if practice_generation.get("status") == "pending":
        assert_equal(practice_generation.get("route"), "practice", "chat practice generation route")
        practice_job_id = assert_text(practice_generation.get("job_id"), "chat practice generation job_id")
        if "retry_after_ms" not in practice_generation:
            raise AssertionError(f"chat practice generation response must include retry_after_ms: {practice_generation}")
        if _bool_value(practice_generation.get("web_search_attempted")) or _bool_value(practice_generation.get("web_search_used")):
            raise AssertionError(f"practice_generation without allow_web must not use web search: {practice_generation}")
        completed_practice = poll_job_until_completed(ctx, practice_job_id, timeout_seconds=60.0)
        practice_result = assert_mapping(completed_practice.get("response"), "chat practice generation poll response")
        practice_context = completed_practice
    elif practice_generation.get("status") == "completed":
        practice_result = practice_generation
        practice_context = practice_generation
    else:
        raise AssertionError(f"chat practice generation status must be pending or completed: {practice_generation}")
    assert_equal(practice_result.get("question_type"), "practice_generation", "completed chat practice generation question_type")
    assert_equal(practice_result.get("route"), "practice", "completed chat practice generation route")
    practice_items = practice_result.get("quiz_items")
    if not isinstance(practice_items, list) or not practice_items:
        raise AssertionError(f"chat-routed practice_generation must return quiz_items from AI Worker: {practice_context}")
    practice_quiz_request = assert_mapping(
        practice_result.get("quiz_request"),
        "chat-routed practice_generation quiz_request",
    )
    assert_equal(
        practice_quiz_request.get("subject_id"),
        ctx.subject_id,
        "chat-routed practice_generation quiz_request subject_id",
    )
    assert_equal(
        practice_quiz_request.get("notebook_id"),
        ctx.subject_id,
        "chat-routed practice_generation quiz_request notebook_id",
    )
    for index, raw_item in enumerate(practice_items):
        item = assert_mapping(raw_item, f"chat-routed practice_generation quiz_items[{index}]")
        assert_equal(item.get("subject_id"), ctx.subject_id, f"practice generation smoke quiz item {index} subject_id")
        assert_equal(item.get("notebook_id"), ctx.subject_id, f"practice generation smoke quiz item {index} notebook_id")
        assert_equal(item.get("source_type"), "ai_worker", f"practice generation smoke quiz item {index} source_type")
        assert_equal(
            item.get("source_name"),
            "QuestionGenerationGraph",
            f"practice generation smoke quiz item {index} source_name",
        )

    malformed_practice_poll = force_malformed_practice_generation_chat(ctx)
    malformed_practice_error = assert_mapping(
        malformed_practice_poll.get("error"),
        "malformed practice generation poll error",
    )
    assert_equal(
        malformed_practice_error.get("code"),
        "practice_generation_contract_violation",
        "malformed practice generation failure code",
    )
    assert_equal(
        malformed_practice_error.get("reason"),
        "practice_generation_result_contract_violation",
        "malformed practice generation failure reason",
    )
    assert_equal(
        malformed_practice_error.get("field"),
        "quiz_items[0].options",
        "malformed practice generation failure field",
    )
    wrong_classification_poll = force_wrong_practice_classification_chat(ctx)
    wrong_classification_error = assert_mapping(
        wrong_classification_poll.get("error"),
        "wrong practice classification poll error",
    )
    assert_equal(
        wrong_classification_error.get("code"),
        "ai_result_contract_violation",
        "wrong practice classification failure code",
    )
    assert_equal(
        wrong_classification_error.get("reason"),
        "chat_response_contract_violation",
        "wrong practice classification failure reason",
    )
    assert_equal(
        wrong_classification_error.get("field"),
        "final_response.question_type",
        "wrong practice classification failure field",
    )
    wrong_qa_classification_poll = force_wrong_qa_classification_chat(ctx)
    wrong_qa_classification_error = assert_mapping(
        wrong_qa_classification_poll.get("error"),
        "wrong QA classification poll error",
    )
    assert_equal(
        wrong_qa_classification_error.get("code"),
        "ai_result_contract_violation",
        "wrong QA classification failure code",
    )
    assert_equal(
        wrong_qa_classification_error.get("reason"),
        "chat_response_contract_violation",
        "wrong QA classification failure reason",
    )
    assert_equal(
        wrong_qa_classification_error.get("field"),
        "final_response.question_type",
        "wrong QA classification failure field",
    )
    route_mismatch_poll = force_worker_route_mismatch_practice_generation_chat(ctx)
    route_mismatch_error = assert_mapping(
        route_mismatch_poll.get("error"),
        "worker route mismatch poll error",
    )
    assert_equal(
        route_mismatch_error.get("code"),
        "ai_task_route_mismatch",
        "worker route mismatch failure code",
    )
    assert_equal(
        route_mismatch_error.get("reason"),
        "ai_task_route_mismatch",
        "worker route mismatch failure reason",
    )
    assert_equal(
        route_mismatch_error.get("expected_task_type"),
        "practice_generation",
        "worker route mismatch expected task type",
    )
    assert_equal(
        route_mismatch_error.get("actual_task_type"),
        "qa",
        "worker route mismatch actual task type",
    )

    sse_body = ctx.api.post_text(
        public_path("streamChat"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "1+1等于几",
            "allow_web": False,
            "client_request_id": "smoke-sse-simple",
        },
        headers={"Accept": "text/event-stream"},
    )
    assert_sse_events(
        sse_body,
        ["status", "routing", "retrieval", "answer_delta", "explanation", "quiz", "memory", "done"],
    )
    if '"final_answer":"2"' not in sse_body and "final_answer:2" not in sse_body:
        raise AssertionError(f"SSE explanation event must include final answer 2: {sse_body}")

    pending = ctx.api.post(
        public_path("chatSync"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "question": "详细解释 HTTP 的请求响应过程",
            "allow_web": False,
            "client_request_id": "smoke-qa",
        },
    )
    if pending.get("status") == "pending":
        job_id = assert_text(pending.get("job_id"), "pending chat job_id")
        duplicate = ctx.api.post(
            public_path("chatSync"),
            {
                "user_id": ctx.user_id,
                "session_id": ctx.session_id,
                "subject_id": ctx.subject_id,
                "question": "详细解释 HTTP 的请求响应过程",
                "allow_web": False,
                "client_request_id": "smoke-qa",
            },
        )
        duplicate_status = duplicate.get("status")
        if duplicate_status not in {"pending", "completed", "failed"}:
            raise AssertionError(f"duplicate client_request_id should return the same durable job state: {duplicate}")
        assert_equal(duplicate.get("job_id"), job_id, "duplicate client_request_id job_id")
        assert_equal(duplicate.get("request_id"), pending.get("request_id"), "duplicate client_request_id request_id")
        polled = ctx.api.post(public_path("pollChatJob", {"job_id": job_id}))
        if "retry_after_ms" not in polled:
            raise AssertionError(f"poll response must include retry_after_ms: {polled}")
    elif pending.get("status") != "completed":
        raise AssertionError(f"chat sync should return pending or completed, got: {pending}")

    if not ctx.skip_expiration_smoke:
        expired_poll = force_expired_pending_chat(ctx)
        expired_error = assert_mapping(expired_poll.get("error"), "expired pending poll error")
        assert_equal(expired_error.get("code"), "chat_job_expired", "expired pending failure code")
        assert_equal(expired_error.get("reason"), "expired", "expired pending failure reason")
        assert_equal(expired_error.get("task_id"), expired_poll.get("job_id"), "expired pending task_id")
        assert_equal(expired_error.get("job_id"), expired_poll.get("job_id"), "expired pending error job_id")
        if _bool_value(expired_poll.get("retryable")):
            raise AssertionError(f"expired pending job must be non-retryable: {expired_poll}")

    unjudged_external_poll = force_unjudged_external_evidence_chat(ctx)
    unjudged_external_error = assert_mapping(unjudged_external_poll.get("error"), "unjudged external poll error")
    assert_equal(
        unjudged_external_error.get("code"),
        "external_evidence_policy_violation",
        "unjudged external evidence failure code",
    )
    assert_equal(
        unjudged_external_error.get("reason"),
        "external_evidence_requires_judge",
        "unjudged external evidence failure reason",
    )
    unusable_external_poll = force_unusable_external_evidence_chat(ctx)
    unusable_external_error = assert_mapping(unusable_external_poll.get("error"), "unusable external poll error")
    assert_equal(
        unusable_external_error.get("code"),
        "external_evidence_policy_violation",
        "unusable external evidence failure code",
    )
    assert_equal(
        unusable_external_error.get("reason"),
        "external_evidence_requires_judge",
        "unusable external evidence failure reason",
    )


def poll_job_until_completed(ctx: SmokeContext, job_id: str, *, timeout_seconds: float) -> dict[str, Any]:
    deadline = time.time() + max(1.0, timeout_seconds)
    last_response: dict[str, Any] = {}
    while time.time() < deadline:
        last_response = ctx.api.post(public_path("pollChatJob", {"job_id": job_id}))
        if "retry_after_ms" not in last_response:
            raise AssertionError(f"job poll response must include retry_after_ms: {last_response}")
        status = last_response.get("status")
        if status == "completed":
            return last_response
        if status == "failed":
            raise AssertionError(f"job {job_id} failed before completion: {last_response}")
        retry_after_ms = int(last_response.get("retry_after_ms") or 500)
        time.sleep(min(max(retry_after_ms / 1000.0, 0.1), 2.0))
    raise AssertionError(f"job {job_id} did not complete within {timeout_seconds:.1f}s: {last_response}")


def publish_failed_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "failed",
        "final_response": {},
        "quiz_items": [],
        "learning_events": [],
        "tool_invocation_trace": {},
        "evidence_refs": [],
        "external_evidence_judgement": {},
        "error": {
            "code": "smoke_forced_ai_failure",
            "error": "Smoke test forced a failed AI result to verify mobile polling.",
            "reason": "forced_failure_smoke",
            "retryable": False,
            "request_id": request_id,
        },
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
        },
    }
    publish_ai_result(ctx, "qaResult", result, "forced failed AiTaskResult")


def publish_unjudged_external_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "HTTP 最新版本需要参考外部资料。",
            "question_type": "realtime_or_fresh",
            "route": "explain",
            "source_usage": "open_tools",
            "web_search_attempted": False,
            "web_search_used": False,
            "trace_records": [{"stage": "url_evidence_ref_only"}],
        },
        "quiz_items": [],
        "learning_events": [],
        "tool_invocation_trace": {
            "didUseWebSearch": False,
            "toolCalls": [],
        },
        "evidence_refs": ["https://example.test/smoke-unjudged"],
        "external_evidence_judgement": {},
        "error": {},
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
        },
    }
    publish_ai_result(ctx, "qaResult", result, "unjudged URL evidence-ref AiTaskResult")


def publish_unusable_external_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "HTTP 最新版本需要参考外部资料。",
            "question_type": "realtime_or_fresh",
            "route": "explain",
            "source_usage": "web",
            "web_search_attempted": True,
            "web_search_used": True,
            "trace_records": [{"stage": "external_evidence_judge"}],
        },
        "quiz_items": [],
        "learning_events": [],
        "tool_invocation_trace": {
            "didUseWebSearch": True,
            "toolCalls": [{"name": "web_search", "provider": "smoke"}],
        },
        "evidence_refs": ["web-smoke-http"],
        "external_evidence_judgement": {
            "status": "strong",
            "usable_evidence_refs": ["web-smoke-different"],
        },
        "error": {},
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
        },
    }
    publish_ai_result(ctx, "qaResult", result, "judged but unusable evidence-ref AiTaskResult")


def publish_malformed_practice_generation_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "已生成练习题包。",
            "question_type": "practice_generation",
            "route": "practice",
            "quiz_request": {"action": "generate_practice_pack", "count": 1},
            "generation_status": {"runtime": "QuestionGenerationGraph", "status": "completed"},
        },
        "quiz_items": [
            {
                "question_id": "smoke-malformed-practice-q1",
                "question": "栈的基本特征是什么？",
                "options": [
                    {"key": "A", "text": "后进先出"},
                    {"key": "B", "text": "先进先出"},
                ],
                "correct_option": "A",
                "explanation": "这个结果故意缺少 C/D 选项，用于验证 Java consumer 拒绝坏的 practice.generate.result。",
                "knowledge_point": "stack",
            }
        ],
        "learning_events": [],
        "tool_invocation_trace": {},
        "evidence_refs": [],
        "external_evidence_judgement": {},
        "error": {},
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
            "runtime": "QuestionGenerationGraph",
        },
    }
    publish_ai_result(ctx, "practiceGenerateResult", result, "malformed practice-generation AiTaskResult")


def publish_wrong_practice_classification_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "已生成练习题包，但这个结果故意使用 concept/explain 分类。",
            "question_type": "concept",
            "route": "explain",
            "quiz_request": {"action": "generate_practice_pack", "count": 1},
            "generation_status": {"runtime": "QuestionGenerationGraph", "status": "completed"},
        },
        "quiz_items": [
            {
                "question_id": "smoke-wrong-classification-practice-q1",
                "question": "HTTP 响应通常包含什么？",
                "options": [
                    {"key": "A", "text": "状态码、响应头和响应体"},
                    {"key": "B", "text": "只包含端口号"},
                    {"key": "C", "text": "只包含 DNS 记录"},
                    {"key": "D", "text": "只包含客户端 IP"},
                ],
                "correct_option": "A",
                "explanation": "这个结果结构合法，但 public 分类和 durable practice job route 不一致。",
                "knowledge_point": "HTTP",
            }
        ],
        "learning_events": [],
        "tool_invocation_trace": {},
        "evidence_refs": [],
        "external_evidence_judgement": {},
        "error": {},
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
            "runtime": "QuestionGenerationGraph",
            "smoke": "valid_but_wrong_practice_public_classification",
        },
    }
    publish_ai_result(ctx, "practiceGenerateResult", result, "wrong practice public classification AiTaskResult")


def publish_wrong_qa_classification_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "HTTP 是应用层协议，但这个 QA 结果故意冒充 practice 工作流。",
            "question_type": "practice_generation",
            "route": "practice",
            "source_usage": "notebook",
            "web_search_attempted": False,
            "web_search_used": False,
        },
        "quiz_items": [
            {
                "question_id": "smoke-wrong-qa-classification-q1",
                "question": "HTTP 响应通常包含什么？",
                "options": [
                    {"key": "A", "text": "状态码、响应头和响应体"},
                    {"key": "B", "text": "只包含端口号"},
                    {"key": "C", "text": "只包含 DNS 记录"},
                    {"key": "D", "text": "只包含客户端 IP"},
                ],
                "correct_option": "A",
                "explanation": "这个 qa.result 结构故意使用 practice_generation/practice 分类，用于验证 Java consumer 拒绝 QA 结果冒充其他边界。",
                "knowledge_point": "HTTP",
            }
        ],
        "learning_events": [
            {
                "id": "smoke-wrong-qa-classification-event",
                "event_type": "question_answered",
                "user_id": ctx.user_id,
                "concept_id": "HTTP",
            }
        ],
        "tool_invocation_trace": {},
        "evidence_refs": ["notebook:smoke-wrong-qa-classification"],
        "external_evidence_judgement": {},
        "error": {},
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
            "runtime": "existing_python_qagraph",
            "smoke": "qa_result_wrong_public_classification",
        },
    }
    publish_ai_result(ctx, "qaResult", result, "wrong QA public classification AiTaskResult")


def publish_mismatched_practice_generate_command(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    command = {
        "task_id": job_id,
        "request_id": request_id,
        "client_request_id": "ai-task-route-mismatch:" + request_id,
        "user_id": ctx.user_id,
        "session_id": ctx.session_id,
        "notebook_id": ctx.subject_id,
        "task_type": AI_TASK_TYPES["QA"],
        "source_policy": SOURCE_POLICIES["OPEN_TOOLS"],
        "allow_web": False,
        "question": "这个命令故意投递到 practice.generate.request，用于验证 worker route guard。",
        "chat_model": "smoke-model",
        "payload": {
            "smoke": "worker_request_channel_mismatch",
            "expected_task_type": AI_TASK_TYPES["PRACTICE_GENERATION"],
            "actual_task_type": AI_TASK_TYPES["QA"],
        },
        "deadline_ms": 5000,
        "trace_context": {
            "source": "smoke_java_stack",
            "request_id": request_id,
        },
    }
    publish_ai_command(ctx, "practiceGenerateRequest", command, "mismatched practice-generation AiTaskCommand")


def force_completed_internal_trace_chat(ctx: SmokeContext, other_user_id: str) -> None:
    request_id = "smoke-internal-trace-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "详细解释 HTTP trace smoke",
                    "allow_web": False,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_internal_trace_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_qa_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_internal_trace_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"internal trace smoke chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"internal trace smoke chat request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish internal trace smoke result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "internal trace smoke response")
        if response.get("status") == "pending":
            completed = poll_job_until_completed(ctx, request_id, timeout_seconds=10.0)
            response = assert_mapping(completed.get("response"), "internal trace smoke poll response")
        assert_equal(response.get("status"), "completed", "internal trace smoke completed status")
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_qa_request_routing(ctx)

    internal = JsonClient(ctx.conversation_internal_base)
    trace_path = internal_path("getConversationTrace", {"session_id": ctx.session_id}, {"user_id": ctx.user_id})
    trace = internal.get(trace_path)
    assert_equal(trace.get("user_id"), ctx.user_id, "internal trace user_id")
    assert_equal(trace.get("session_id"), ctx.session_id, "internal trace session_id")
    assert_equal(trace.get("has_trace"), True, "internal trace has_trace")
    tool_trace = assert_mapping(trace.get("tool_invocation_trace"), "internal trace tool_invocation_trace")
    assert_equal(tool_trace.get("toolCallCount"), 1, "internal trace toolCallCount")
    assert_equal(tool_trace.get("didUseWebSearch"), False, "internal trace didUseWebSearch")

    cross_user_trace_path = internal_path("getConversationTrace", {"session_id": ctx.session_id}, {"user_id": other_user_id})
    cross_user_trace = internal.get(cross_user_trace_path)
    assert_equal(cross_user_trace.get("user_id"), other_user_id, "cross-user internal trace user_id")
    assert_equal(cross_user_trace.get("session_id"), ctx.session_id, "cross-user internal trace session_id")
    assert_equal(cross_user_trace.get("has_trace"), False, "cross-user internal trace has_trace")


def publish_internal_trace_ai_result(ctx: SmokeContext, job_id: str, request_id: str) -> None:
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "HTTP trace smoke answer.",
            "question_type": "concept",
            "route": "explain",
            "source_usage": "notebook",
            "web_search_attempted": False,
            "web_search_used": False,
            "tool_calls": [{"name": "vector_search", "provider": "pgvector"}],
            "trace_records": [{"stage": "internal_vector_retrieval"}],
        },
        "quiz_items": [],
        "learning_events": [],
        "tool_invocation_trace": {
            "didUseAnyTool": True,
            "didUseWebSearch": False,
            "toolCallCount": 1,
            "toolCalls": [{"name": "vector_search", "provider": "pgvector"}],
            "traceSource": "smoke-internal-trace",
        },
        "evidence_refs": ["notebook:smoke-internal-trace"],
        "external_evidence_judgement": {},
        "error": {},
        "metrics": {
            "source": "smoke_java_stack",
            "request_id": request_id,
        },
    }
    publish_ai_result(ctx, "qaResult", result, "internal trace smoke AiTaskResult")


def publish_ai_result(ctx: SmokeContext, channel_name: str, result: dict[str, Any], label: str) -> None:
    publish_ai_message(ctx, channel_name, result, label)


def publish_ai_command(ctx: SmokeContext, channel_name: str, command: dict[str, Any], label: str) -> None:
    publish_ai_message(ctx, channel_name, command, label)


def publish_ai_message(ctx: SmokeContext, channel_name: str, payload: dict[str, Any], label: str) -> None:
    management = JsonClient(
        ctx.rabbitmq_management_base,
        basic_auth=(ctx.rabbitmq_user, ctx.rabbitmq_password),
    )
    exchange = ai_task_exchange(channel_name)
    routing_key = ai_task_routing_key(channel_name)
    publish_response = management.post(
        f"/exchanges/%2F/{parse.quote(exchange, safe='')}/publish",
        {
            "properties": {"content_type": "application/json"},
            "routing_key": routing_key,
            "payload": json.dumps(payload, ensure_ascii=False),
            "payload_encoding": "string",
        },
    )
    if publish_response.get("routed") is not True:
        raise AssertionError(f"{label} was not routed to {routing_key}: {publish_response}")


def ai_task_request_queue_name(channel_name: str) -> str:
    return "ai." + ai_task_routing_key(channel_name)


def pause_qa_request_routing(ctx: SmokeContext) -> None:
    update_ai_request_binding(ctx, "qaRequest", "JAVA_STACK_QA_REQUEST_QUEUE", bind=False)


def resume_qa_request_routing(ctx: SmokeContext) -> None:
    update_ai_request_binding(ctx, "qaRequest", "JAVA_STACK_QA_REQUEST_QUEUE", bind=True)


def pause_practice_generate_request_routing(ctx: SmokeContext) -> None:
    update_ai_request_binding(
        ctx,
        "practiceGenerateRequest",
        "JAVA_STACK_PRACTICE_GENERATE_REQUEST_QUEUE",
        bind=False,
    )


def resume_practice_generate_request_routing(ctx: SmokeContext) -> None:
    update_ai_request_binding(
        ctx,
        "practiceGenerateRequest",
        "JAVA_STACK_PRACTICE_GENERATE_REQUEST_QUEUE",
        bind=True,
    )


def pause_mastery_evaluate_request_routing(ctx: SmokeContext) -> None:
    update_ai_request_binding(
        ctx,
        "masteryEvaluateRequest",
        "JAVA_STACK_MASTERY_EVALUATE_REQUEST_QUEUE",
        bind=False,
    )


def resume_mastery_evaluate_request_routing(ctx: SmokeContext) -> None:
    update_ai_request_binding(
        ctx,
        "masteryEvaluateRequest",
        "JAVA_STACK_MASTERY_EVALUATE_REQUEST_QUEUE",
        bind=True,
    )


def update_ai_request_binding(ctx: SmokeContext, channel_name: str, queue_env_var: str, *, bind: bool) -> None:
    management = JsonClient(
        ctx.rabbitmq_management_base,
        basic_auth=(ctx.rabbitmq_user, ctx.rabbitmq_password),
    )
    exchange = ai_task_exchange(channel_name)
    routing_key = ai_task_routing_key(channel_name)
    queue_name = os.getenv(queue_env_var, ai_task_request_queue_name(channel_name))
    exchange_ref = parse.quote(exchange, safe="")
    queue_ref = parse.quote(queue_name, safe="")
    routing_ref = parse.quote(routing_key, safe="")
    if bind:
        management.post(
            f"/bindings/%2F/e/{exchange_ref}/q/{queue_ref}",
            {"routing_key": routing_key, "arguments": {}},
        )
        return
    try:
        management.delete(f"/bindings/%2F/e/{exchange_ref}/q/{queue_ref}/{routing_ref}")
    except AssertionError as exc:
        if "HTTP Error 404" not in str(exc):
            raise


def force_failed_fresh_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-fresh-with-web-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "今天 HTTP 最新版本是什么？",
                    "allow_web": True,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_failed_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_qa_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_failed_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"fresh with-web chat did not finish after forced failed result: {request_id}")
        if "error" in result:
            raise AssertionError(f"fresh with-web chat request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish forced AI failure result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "fresh with-web forced-failure response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=10.0, require_non_retryable=False)
        else:
            raise AssertionError(f"fresh with-web forced failure should return failed or pending, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "fresh with-web forced failed poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"fresh with-web forced failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_qa_request_routing(ctx)


def force_expired_pending_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-expired-pending-" + ctx.session_id
    pause_qa_request_routing(ctx)
    try:
        response = ctx.api.post(
            public_path("chatSync"),
            {
                "user_id": ctx.user_id,
                "session_id": ctx.session_id,
                "subject_id": ctx.subject_id,
                "question": "详细解释一个会过期的 HTTP 后台任务",
                "allow_web": False,
            },
            headers={"X-Request-ID": request_id},
        )
        if response.get("status") != "pending":
            raise AssertionError(f"expiration smoke must create a pending job before database expiration: {response}")
        if "retry_after_ms" not in response:
            raise AssertionError(f"pending expiration smoke response must include retry_after_ms: {response}")
        job_id = assert_text(response.get("job_id"), "expired pending job_id")
        assert_equal(job_id, request_id, "expired pending request job_id")
        wait_for_job_visible(ctx, job_id, timeout_seconds=5.0)
        expire_pending_chat_job_in_database(ctx, job_id)
        return poll_job_until_failed(ctx, job_id, timeout_seconds=8.0)
    finally:
        resume_qa_request_routing(ctx)


def expire_pending_chat_job_in_database(ctx: SmokeContext, job_id: str) -> None:
    sql = (
        "update conversation.chat_async_jobs "
        "set expires_at = now() - interval '1 second' "
        f"where job_id = {sql_literal(job_id)} and status = 'pending' "
        "returning job_id;"
    )
    command = [
        "docker",
        "exec",
        ctx.postgres_container,
        "psql",
        "-U",
        ctx.postgres_user,
        "-d",
        ctx.postgres_db,
        "-v",
        "ON_ERROR_STOP=1",
        "-At",
        "-c",
        sql,
    ]
    try:
        completed = subprocess.run(
            command,
            capture_output=True,
            text=True,
            timeout=10.0,
            check=False,
        )
    except Exception as exc:  # noqa: BLE001 - smoke output should include the target container
        raise AssertionError(
            f"failed to expire chat job {job_id} through PostgreSQL container {ctx.postgres_container}: {exc}"
        ) from exc
    if completed.returncode != 0:
        raise AssertionError(
            "failed to expire chat job through PostgreSQL "
            f"(container={ctx.postgres_container}, db={ctx.postgres_db}, user={ctx.postgres_user}): "
            f"{completed.stderr.strip() or completed.stdout.strip()}"
        )
    if job_id not in completed.stdout.split():
        raise AssertionError(
            f"expiration smoke did not update a pending durable chat job {job_id}: {completed.stdout!r}"
        )


def sql_literal(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def force_malformed_practice_generation_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-malformed-practice-result-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "给我出一道栈的练习题",
                    "allow_web": False,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_malformed_practice_generation_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_practice_generate_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_malformed_practice_generation_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"malformed practice generation chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"malformed practice generation request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish malformed practice generation result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "malformed practice generation response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=10.0)
        else:
            raise AssertionError(f"malformed practice generation result must fail, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "malformed practice generation failed poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"malformed practice generation failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_practice_generate_request_routing(ctx)


def force_wrong_practice_classification_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-wrong-practice-classification-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "给我出一道 HTTP 分类校验练习题",
                    "allow_web": False,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_wrong_practice_classification_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_practice_generate_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_wrong_practice_classification_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"wrong practice classification chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"wrong practice classification request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish wrong practice classification result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "wrong practice classification response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=10.0)
        else:
            raise AssertionError(f"wrong practice classification result must fail, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "wrong practice classification failed poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"wrong practice classification failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_practice_generate_request_routing(ctx)


def force_wrong_qa_classification_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-wrong-qa-classification-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "解释 HTTP 的请求响应模型",
                    "allow_web": False,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_wrong_qa_classification_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_qa_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_wrong_qa_classification_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"wrong QA classification chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"wrong QA classification request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish wrong QA classification result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "wrong QA classification response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=10.0)
        else:
            raise AssertionError(f"wrong QA classification result must fail, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "wrong QA classification failed poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"wrong QA classification failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_qa_request_routing(ctx)


def force_worker_route_mismatch_practice_generation_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-worker-route-mismatch-" + ctx.session_id
    result: dict[str, Any] = {}

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "给我出一道队列错投验证练习题",
                    "allow_web": False,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    pause_practice_generate_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        resume_practice_generate_request_routing(ctx)
        publish_mismatched_practice_generate_command(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"worker route mismatch practice generation chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"worker route mismatch request failed: {result['error']}") from result["error"]
        response = assert_mapping(result.get("response"), "worker route mismatch response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=15.0)
        else:
            raise AssertionError(f"worker route mismatch result must fail, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "worker route mismatch failed poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"worker route mismatch failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        resume_practice_generate_request_routing(ctx)


def force_unjudged_external_evidence_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-unjudged-external-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "今天 HTTP 最新版本是什么？",
                    "allow_web": True,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_unjudged_external_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_qa_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_unjudged_external_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"fresh with unjudged external evidence chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"fresh with unjudged external evidence request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish unjudged external evidence result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "fresh with unjudged external evidence response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=10.0)
        else:
            raise AssertionError(f"unjudged external evidence should fail or stay pending until rejected, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "unjudged external evidence poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"unjudged external evidence failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_qa_request_routing(ctx)


def force_unusable_external_evidence_chat(ctx: SmokeContext) -> dict[str, Any]:
    request_id = "smoke-unusable-external-" + ctx.session_id
    result: dict[str, Any] = {}
    stop_publishing = threading.Event()
    publish_errors: list[str] = []

    def post_chat() -> None:
        try:
            result["response"] = ctx.api.post(
                public_path("chatSync"),
                {
                    "user_id": ctx.user_id,
                    "session_id": ctx.session_id,
                    "subject_id": ctx.subject_id,
                    "question": "今天 HTTP 最新版本是什么？",
                    "allow_web": True,
                },
                headers={"X-Request-ID": request_id},
            )
        except BaseException as exc:  # noqa: BLE001 - surface async request failure in smoke output
            result["error"] = exc

    def publish_result_until_terminal() -> None:
        deadline = time.time() + 4.0
        while not stop_publishing.is_set() and time.time() < deadline:
            try:
                publish_unusable_external_ai_result(ctx, request_id, request_id)
            except AssertionError as exc:
                publish_errors.append(str(exc))
            time.sleep(0.01)

    pause_qa_request_routing(ctx)
    try:
        thread = threading.Thread(target=post_chat, daemon=True)
        thread.start()
        publisher = threading.Thread(target=publish_result_until_terminal, daemon=True)
        publisher.start()
        wait_for_job_visible(ctx, request_id, timeout_seconds=5.0)
        publish_unusable_external_ai_result(ctx, request_id, request_id)
        thread.join(timeout=15.0)
        if thread.is_alive():
            raise AssertionError(f"fresh with unusable judged external evidence chat did not finish: {request_id}")
        if "error" in result:
            raise AssertionError(f"fresh with unusable judged external evidence request failed: {result['error']}") from result["error"]
        if "response" not in result and publish_errors:
            raise AssertionError(f"failed to publish unusable judged external evidence result: {publish_errors[-1]}")
        response = assert_mapping(result.get("response"), "fresh with unusable judged external evidence response")
        status = response.get("status")
        if status == "failed":
            failed_poll = ctx.api.post(public_path("pollChatJob", {"job_id": request_id}))
        elif status == "pending":
            failed_poll = poll_job_until_failed(ctx, request_id, timeout_seconds=10.0)
        else:
            raise AssertionError(f"unusable judged external evidence should fail or stay pending until rejected, got: {response}")
        assert_equal(failed_poll.get("status"), "failed", "unusable judged external evidence poll status")
        if "retry_after_ms" not in failed_poll:
            raise AssertionError(f"unusable judged external evidence failed poll must include retry_after_ms: {failed_poll}")
        return failed_poll
    finally:
        stop_publishing.set()
        if "publisher" in locals():
            publisher.join(timeout=2.0)
        resume_qa_request_routing(ctx)


def wait_for_job_visible(ctx: SmokeContext, job_id: str, *, timeout_seconds: float) -> None:
    deadline = time.time() + max(1.0, timeout_seconds)
    internal = JsonClient(ctx.conversation_internal_base)
    last_error = ""
    while time.time() < deadline:
        try:
            response = internal.post(
                service_public_path("pollChatJob", {"job_id": job_id}),
                headers={"X-Authenticated-User-ID": ctx.user_id},
            )
            if response.get("status") in {"pending", "completed", "failed"}:
                return
        except AssertionError as exc:
            last_error = str(exc)
        time.sleep(0.05)
    raise AssertionError(f"job {job_id} was not visible before forced result publish: {last_error}")


def poll_job_until_failed(
    ctx: SmokeContext,
    job_id: str,
    *,
    timeout_seconds: float,
    require_non_retryable: bool = True,
) -> dict[str, Any]:
    deadline = time.time() + max(1.0, timeout_seconds)
    last_response: dict[str, Any] = {}
    while time.time() < deadline:
        last_response = ctx.api.post(public_path("pollChatJob", {"job_id": job_id}))
        if "retry_after_ms" not in last_response:
            raise AssertionError(f"failed job poll response must include retry_after_ms: {last_response}")
        status = last_response.get("status")
        if status == "failed":
            if require_non_retryable and ("retryable" not in last_response or _bool_value(last_response.get("retryable"))):
                raise AssertionError(f"failed job poll response must be non-retryable: {last_response}")
            return last_response
        if status == "completed":
            raise AssertionError(f"forced failed job {job_id} completed unexpectedly: {last_response}")
        retry_after_ms = int(last_response.get("retry_after_ms") or 500)
        time.sleep(min(max(retry_after_ms / 1000.0, 0.1), 1.0))
    raise AssertionError(f"job {job_id} did not fail within {timeout_seconds:.1f}s: {last_response}")


def poll_job_until_completed(ctx: SmokeContext, job_id: str, *, timeout_seconds: float) -> dict[str, Any]:
    deadline = time.time() + max(1.0, timeout_seconds)
    last_response: dict[str, Any] = {}
    while time.time() < deadline:
        last_response = ctx.api.post(public_path("pollChatJob", {"job_id": job_id}))
        if "retry_after_ms" not in last_response:
            raise AssertionError(f"completed job poll response must include retry_after_ms: {last_response}")
        status = last_response.get("status")
        if status == "completed":
            return last_response
        if status == "failed":
            raise AssertionError(f"forced completed job {job_id} failed unexpectedly: {last_response}")
        retry_after_ms = int(last_response.get("retry_after_ms") or 500)
        time.sleep(min(max(retry_after_ms / 1000.0, 0.1), 1.0))
    raise AssertionError(f"job {job_id} did not complete within {timeout_seconds:.1f}s: {last_response}")


def run_practice_smoke(ctx: SmokeContext) -> None:
    pack = ctx.api.post(
        public_path("createPracticePack"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "request_text": "生成一道栈的选择题",
            "client_request_id": "smoke-practice-pack",
        },
    )
    items = pack.get("items")
    if not isinstance(items, list) or not items:
        raise AssertionError(f"practice pack must include items: {pack}")
    first_item = assert_mapping(items[0], "first practice item")
    selected_option = str(first_item.get("correct_option") or first_item.get("correctOption") or "A")
    attempt = ctx.api.post(
        public_path("submitPracticeAttempt"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id,
            "subject_id": ctx.subject_id,
            "quiz_item": first_item,
            "selected_option": selected_option,
            "client_request_id": "smoke-practice-attempt",
        },
    )
    if not str(attempt.get("analysis_status") or attempt.get("analysisStatus") or ""):
        raise AssertionError(f"practice attempt must include analysis_status: {attempt}")
    duplicate_attempt = ctx.api.post(
        public_path("submitPracticeAttempt"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id + "-retry-body-must-not-win",
            "subject_id": ctx.subject_id,
            "quiz_item": first_item,
            "selected_option": "B" if selected_option == "A" else "A",
            "client_request_id": "smoke-practice-attempt",
        },
    )
    duplicate_status = str(field(duplicate_attempt, "analysis_status", "analysisStatus") or "")
    if duplicate_status != PRACTICE_ATTEMPT_ANALYSIS_STATUSES["DUPLICATE"]:
        raise AssertionError(f"duplicate practice attempt must reuse client_request_id idempotency: {duplicate_attempt}")
    wait_for_practice_attempt_projection(
        ctx,
        assert_text(field(first_item, "knowledge_point", "knowledgePoint"), "practice attempt knowledge_point"),
        timeout_seconds=8.0,
    )
    generated_pack = JsonClient(ctx.practice_internal_base).post(
        internal_path("persistGeneratedPracticePack"),
        {
            "user_id": ctx.user_id,
            "session_id": ctx.session_id + "-generated",
            "subject_id": ctx.subject_id,
            "request_text": "AI Worker 生成的 HTTP 练习题包",
            "client_request_id": "ai-task:smoke-practice-generated",
            "quiz_request": {"action": "generate_practice_pack", "count": 1},
            "items": [
                {
                    "question_id": "smoke-ai-q1",
                    "question": "HTTP 的请求响应模型中，服务端通常返回什么？",
                    "options": [
                        {"key": "A", "text": "状态码、响应头和响应体"},
                        {"key": "B", "text": "只返回端口号"},
                        {"key": "C", "text": "只返回客户端 IP"},
                        {"key": "D", "text": "只返回 DNS 记录"}
                    ],
                    "correct_option": "A",
                    "explanation": "HTTP 响应通常包含状态码、响应头和响应体。",
                    "knowledge_point": "HTTP"
                }
            ],
            "generation_status": {"runtime": "QuestionGenerationGraph", "status": "completed"},
            "message": "AI Worker 已生成题包。",
        },
        headers={"X-Authenticated-User-ID": ctx.user_id},
    )
    generated_items = generated_pack.get("items")
    if not isinstance(generated_items, list) or not generated_items:
        raise AssertionError(f"generated practice pack must persist items: {generated_pack}")
    latest = ctx.api.get(public_path("latestQuiz", {"user_id": ctx.user_id}), query={"subject_id": ctx.subject_id})
    if latest.get("session_id") != ctx.session_id + "-generated":
        raise AssertionError(f"latest quiz should reflect generated internal pack: {latest}")
    mismatched_latest = ctx.api.request_error("GET", public_path("latestQuiz", {"user_id": "smoke-practice-mismatch"}))
    assert_equal(mismatched_latest.get("status"), 403, "mismatched latest quiz user status")
    assert_equal(
        assert_mapping(mismatched_latest.get("json"), "mismatched latest quiz error").get("reason"),
        "forbidden",
        "mismatched latest quiz reason",
    )
    memory = ctx.api.get(public_path("userMemory", {"user_id": ctx.user_id}))
    if not isinstance(memory.get("weak_points"), list) or not isinstance(memory.get("error_count"), dict):
        raise AssertionError(f"user memory read model must expose weak_points and error_count: {memory}")
    mismatched_memory = ctx.api.request_error("GET", public_path("userMemory", {"user_id": "smoke-mastery-mismatch"}))
    assert_equal(mismatched_memory.get("status"), 403, "mismatched memory user status")
    assert_equal(
        assert_mapping(mismatched_memory.get("json"), "mismatched memory error").get("reason"),
        "forbidden",
        "mismatched memory reason",
    )
    mastery = ctx.api.get(public_path("knowledgeMastery", {"user_id": ctx.user_id}), query={"subject_id": ctx.subject_id})
    if mastery.get("user_id") != ctx.user_id or not isinstance(mastery.get("items"), list):
        raise AssertionError(f"knowledge mastery read model must return user_id and items: {mastery}")
    learning_center = ctx.api.get(public_path("learningCenter", {"user_id": ctx.user_id}), query={"subject_id": ctx.subject_id})
    if not isinstance(learning_center, dict):
        raise AssertionError(f"learning-center must return object: {learning_center}")


def wait_for_practice_attempt_projection(ctx: SmokeContext, knowledge_point: str, *, timeout_seconds: float) -> dict[str, Any]:
    deadline = time.time() + max(1.0, timeout_seconds)
    last_state: dict[str, Any] = {}
    while time.time() < deadline:
        memory = ctx.api.get(public_path("userMemory", {"user_id": ctx.user_id}))
        mastery = ctx.api.get(
            public_path("knowledgeMastery", {"user_id": ctx.user_id}),
            query={"subject_id": ctx.subject_id, "limit": 25},
        )
        learning_center = ctx.api.get(
            public_path("learningCenter", {"user_id": ctx.user_id}),
            query={"subject_id": ctx.subject_id},
        )
        mastery_item = find_mastery_item(mastery, knowledge_point)
        last_state = {"memory": memory, "mastery": mastery, "learning_center": learning_center}
        if (
                mastery_item
                and int(field(mastery_item, "attempt_count", "attemptCount") or 0) >= 1
                and int(field(mastery_item, "correct_count", "correctCount") or 0) >= 1
                and knowledge_point in (memory.get("recent_topics") or [])
                and learning_center_has_concept(learning_center, ctx.subject_id, knowledge_point)
        ):
            return {
                "memory": memory,
                "mastery_item": mastery_item,
                "learning_center": learning_center,
            }
        time.sleep(0.2)
    raise AssertionError(
        f"dashboard refresh should project practice attempt {knowledge_point!r}: {last_state}"
    )


def find_mastery_item(mastery: dict[str, Any], knowledge_point: str) -> dict[str, Any] | None:
    items = mastery.get("items")
    if not isinstance(items, list):
        return None
    for item in items:
        if isinstance(item, dict) and field(item, "knowledge_point", "knowledgePoint") == knowledge_point:
            return item
    return None


def learning_center_has_concept(learning_center: dict[str, Any], subject_id: str, knowledge_point: str) -> bool:
    for concept in learning_center_concepts(learning_center):
        if (
                field(concept, "subject_id", "subjectId") == subject_id
                and (
                    field(concept, "concept_name", "conceptName") == knowledge_point
                    or field(concept, "concept_id", "conceptId") == knowledge_point
                )
        ):
            return True
    return False


def learning_center_concepts(learning_center: dict[str, Any]) -> list[dict[str, Any]]:
    concepts: list[dict[str, Any]] = []
    subjects = learning_center.get("subjects")
    for subject in subjects if isinstance(subjects, list) else []:
        if not isinstance(subject, dict):
            continue
        chapters = subject.get("chapters")
        for chapter in chapters if isinstance(chapters, list) else []:
            if not isinstance(chapter, dict):
                continue
            topics = chapter.get("topics")
            for topic in topics if isinstance(topics, list) else []:
                if not isinstance(topic, dict):
                    continue
                topic_concepts = topic.get("concepts")
                if isinstance(topic_concepts, list):
                    concepts.extend(item for item in topic_concepts if isinstance(item, dict))
    return concepts


def run_settings_smoke(ctx: SmokeContext) -> None:
    config = ctx.api.get(public_path("getModelSettings"))
    current_model = assert_text(field(config, "current_model", "currentModel"), "settings current_model")
    embedding_model = assert_text(field(config, "embedding_model", "embeddingModel"), "settings embedding_model")
    available_models = field(config, "available_models", "availableModels")
    if not isinstance(available_models, list) or not available_models:
        raise AssertionError(f"settings model config must expose available_models: {config}")
    if not any(isinstance(item, dict) and field(item, "id") == current_model for item in available_models):
        raise AssertionError(f"settings available_models must include current_model {current_model}: {config}")
    switching_status = str(field(config, "model_switching_status", "modelSwitchingStatus") or "").strip()
    if switching_status not in set(MODEL_SWITCHING_STATUSES.values()):
        raise AssertionError(f"settings model config must expose generated model_switching_status enum: {config}")

    health = ctx.api.get(public_path("modelHealth"), query={"chat_model": current_model})
    if field(health, "chat_model", "chatModel") != current_model:
        raise AssertionError(f"settings model health must reflect requested chat_model {current_model}: {health}")
    if field(health, "chat_model_ok", "chatModelOk") is None:
        raise AssertionError(f"settings model health response malformed: {health}")
    health_switching_status = str(field(health, "model_switching_status", "modelSwitchingStatus") or "").strip()
    if health_switching_status not in set(MODEL_SWITCHING_STATUSES.values()):
        raise AssertionError(f"settings model health must expose generated model_switching_status enum: {health}")
    for capability in ("supports_tool_calling", "supports_structured_output"):
        if field(health, capability, camel_alias(capability)) is None:
            raise AssertionError(f"settings model health missing {capability}: {health}")

    langsmith = ctx.api.get(public_path("langsmithHealth"))
    for required_field in (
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
        if field(langsmith, required_field, camel_alias(required_field)) is None:
            raise AssertionError(f"settings LangSmith health missing {required_field}: {langsmith}")
    langsmith_status = str(field(langsmith, "status", "status") or "").strip()
    if langsmith_status not in set(LANGSMITH_HEALTH_STATUSES.values()):
        raise AssertionError(f"settings LangSmith health must expose generated status enum: {langsmith}")
    if "api_key" in json.dumps(langsmith, ensure_ascii=False).lower().replace("has_api_key", ""):
        raise AssertionError(f"settings LangSmith health must not expose raw API key material: {langsmith}")

    switching_enabled = _bool_value(field(config, "model_switching_enabled", "modelSwitchingEnabled"))
    health_ok = _bool_value(field(health, "chat_model_ok", "chatModelOk"))
    rejected = ctx.api.request_error(
        "PUT",
        public_path("updateModelSettings"),
        payload={"chat_model": current_model},
    )
    assert_admin_gated_public_error(rejected, "public settings model update")
    if switching_enabled and not health_ok:
        if not str(field(health, "chat_model_error", "chatModelError") or "").strip():
            raise AssertionError(f"settings unhealthy selectable model must explain credential boundary: {health}")
        return


def run_mastery_trigger_smoke(ctx: SmokeContext) -> None:
    direct_event_id = f"smoke-learning-event-{ctx.session_id}"
    scheduled_event_id = f"smoke-scheduled-mastery-event-{ctx.session_id}"
    mastery_result_event_id = f"smoke-mastery-result-event-{ctx.session_id}"
    pause_mastery_evaluate_request_routing(ctx)
    try:
        result = JsonClient(ctx.conversation_internal_base).post(
            internal_path("startMasteryEvaluation"),
            {
                "user_id": ctx.user_id,
                "session_id": ctx.session_id,
                "subject_id": ctx.subject_id,
                "question": "评估 HTTP 相关掌握度",
                "client_request_id": f"smoke-mastery-evaluation-{ctx.session_id}",
                "payload": {
                    "learning_events": [
                        {
                            "id": direct_event_id,
                            "event_type": "practice_attempted",
                            "user_id": ctx.user_id,
                            "subject_id": ctx.subject_id,
                            "payload": {"knowledge_point": "HTTP", "is_correct": True},
                        }
                    ]
                },
            },
        )
        if result.get("status") not in {"pending", "completed"}:
            raise AssertionError(f"mastery evaluation trigger should return pending/completed: {result}")
        job_id = assert_text(result.get("job_id"), "mastery evaluation trigger job_id")
        request_id = assert_text(result.get("request_id"), "mastery evaluation trigger request_id")
        if "retry_after_ms" not in result:
            raise AssertionError(f"mastery evaluation trigger response malformed: {result}")
        if result.get("status") == "pending":
            wait_for_job_visible(ctx, job_id, timeout_seconds=5.0)
            publish_mastery_evaluation_ai_result(ctx, job_id, request_id, mastery_result_event_id)
            completed = poll_job_until_completed(ctx, job_id, timeout_seconds=10.0)
            response = assert_mapping(completed.get("response"), "mastery evaluate result poll response")
            assert_equal(response.get("status"), "completed", "mastery evaluate result response status")
            if "掌握度" not in str(response.get("final_answer") or ""):
                raise AssertionError(f"mastery evaluate result should preserve final answer: {completed}")
            wait_for_mastery_projection(ctx, mastery_result_event_id, timeout_seconds=8.0)
    finally:
        resume_mastery_evaluate_request_routing(ctx)
    append = JsonClient(ctx.mastery_internal_base).post(
        internal_path("appendLearningEvents"),
        {
            "events": [
                {
                    "id": scheduled_event_id,
                    "event_type": "qa.exposure",
                    "user_id": ctx.user_id,
                    "subject_id": ctx.subject_id,
                    "payload": {
                        "knowledge_point": "HTTP",
                        "session_id": ctx.session_id,
                        "subject_id": ctx.subject_id,
                    },
                }
            ]
        },
    )
    if int(append.get("inserted") or 0) != 1:
        raise AssertionError(f"mastery event append should insert one event: {append}")
    trigger_payload = {"limit": 10, "max_events_per_batch": 2, "user_id": ctx.user_id, "subject_id": ctx.subject_id}
    mastery_client = JsonClient(ctx.mastery_internal_base)
    triggered = mastery_client.post(internal_path("triggerPendingMasteryEvaluations"), trigger_payload)
    triggered_batches = int(field(triggered, "triggered_batches", "triggeredBatches") or 0)
    triggered_events = int(field(triggered, "triggered_events", "triggeredEvents") or 0)
    failed_batches = int(field(triggered, "failed_batches", "failedBatches") or 0)
    consumed_events = int(field(triggered, "consumed_events", "consumedEvents") or 0)
    if triggered_batches != 1 or triggered_events != 1 or failed_batches != 0 or consumed_events < 1:
        raise AssertionError(f"scheduled mastery trigger should enqueue this smoke event and drain safely: {triggered}")
    repeated = mastery_client.post(internal_path("triggerPendingMasteryEvaluations"), trigger_payload)
    repeated_failed = int(field(repeated, "failed_batches", "failedBatches") or 0)
    repeated_triggered = int(field(repeated, "triggered_events", "triggeredEvents") or 0)
    if repeated_failed != 0 or repeated_triggered != 0:
        raise AssertionError(f"scheduled mastery trigger should be idempotent for this smoke event: {repeated}")


def publish_mastery_evaluation_ai_result(
        ctx: SmokeContext,
        job_id: str,
        request_id: str,
        event_id: str,
) -> None:
    concept_id = "http-smoke-mastery-result"
    result = {
        "task_id": job_id,
        "status": "completed",
        "final_response": {
            "final_answer": "HTTP smoke 掌握度评估已完成。",
            "question_type": "mastery_evaluation",
            "route": "mastery",
            "source_usage": "mastery_service",
            "web_search_attempted": False,
            "web_search_used": False,
            "trace_records": [{"stage": "mastery_evaluate_result_smoke"}],
        },
        "quiz_items": [],
        "learning_events": [
            {
                "id": event_id,
                "event_type": "mastery_updated",
                "user_id": ctx.user_id,
                "subject_id": ctx.subject_id,
                "concept_id": concept_id,
                "payload": {
                    "knowledge_point": "HTTP smoke mastery result",
                    "concept_id": concept_id,
                    "subject_id": ctx.subject_id,
                    "session_id": ctx.session_id,
                    "mastery_score": 0.72,
                    "p_mastery": 0.72,
                },
            }
        ],
        "tool_invocation_trace": {},
        "evidence_refs": [],
        "external_evidence_judgement": {},
        "error": {},
        "metrics": {
            "request_id": request_id,
            "runtime": "smoke_mastery_evaluation_result",
        },
    }
    publish_ai_result(ctx, "masteryEvaluateResult", result, "mastery evaluation smoke AiTaskResult")


def wait_for_mastery_projection(ctx: SmokeContext, event_id: str, *, timeout_seconds: float) -> dict[str, Any]:
    deadline = time.time() + max(1.0, timeout_seconds)
    last_mastery: dict[str, Any] = {}
    last_matching_item: dict[str, Any] = {}
    while time.time() < deadline:
        last_mastery = ctx.api.get(
            public_path("knowledgeMastery", {"user_id": ctx.user_id}),
            query={"subject_id": ctx.subject_id, "limit": 25},
        )
        items = last_mastery.get("items")
        if isinstance(items, list):
            for item in items:
                if not isinstance(item, dict):
                    continue
                if (
                        field(item, "concept_id", "conceptId") == "http-smoke-mastery-result"
                        or field(item, "knowledge_point", "knowledgePoint") == "HTTP smoke mastery result"
                ):
                    last_matching_item = item
                    score = _float_value(field(item, "mastery_score", "masteryScore", "p_mastery", "pMastery"), -1.0)
                    if score >= 70.0:
                        return item
        time.sleep(0.2)
    raise AssertionError(
        f"mastery evaluate result event {event_id} was not projected with mastery projection score >= 70: "
        f"last_matching_item={last_matching_item}, last_mastery={last_mastery}"
    )


def wait_for_embedding_ready(ctx: SmokeContext, *, timeout_seconds: float) -> dict[str, Any]:
    deadline = time.time() + max(1.0, timeout_seconds)
    last_status: dict[str, Any] = {}
    while time.time() < deadline:
        last_status = ctx.api.get(public_path("notebookKnowledgeStatus", {"subject_id": ctx.subject_id}))
        if int(field(last_status, "doc_count", "docCount") or 0) > 0 and _bool_value(field(last_status, "embedding_ready", "embeddingReady")):
            return last_status
        time.sleep(2.0)
    raise AssertionError(f"embedding rebuild did not mark chunks ready within {timeout_seconds:.1f}s: {last_status}")


def assert_pgvector_retrieval(ctx: SmokeContext) -> None:
    vector = JsonClient(ctx.ai_worker_base).get(
        internal_path("searchAiWorkerPgvector"),
        query={"notebook_id": ctx.subject_id, "user_id": ctx.user_id, "query": "HTTP", "top_k": 3},
    )
    vector_chunks = vector.get("chunks")
    if not isinstance(vector_chunks, list) or not vector_chunks:
        raise AssertionError(f"ai-worker vector search must return PGVector chunks: {vector}")

    retrieval = JsonClient(ctx.knowledge_internal_base).get(
        internal_path("getNotebookRetrievalContext", {"notebook_id": ctx.subject_id}),
        query={"user_id": ctx.user_id, "query": "HTTP", "top_k": 3},
    )
    chunks = retrieval.get("chunks")
    if not isinstance(chunks, list) or not chunks:
        raise AssertionError(f"knowledge-service retrieval-context must return chunks after vector rebuild: {retrieval}")
    pgvector_chunks = [
        chunk for chunk in chunks
        if isinstance(chunk, dict)
        and isinstance(chunk.get("metadata"), dict)
        and chunk["metadata"].get("retrieval_runtime") == "pgvector"
    ]
    if not pgvector_chunks:
        raise AssertionError(f"knowledge-service retrieval-context must use PGVector-first chunks: {retrieval}")


def run_session_smoke(ctx: SmokeContext) -> None:
    sessions = ctx.api.get(public_path("listSessions", {"user_id": ctx.user_id}))
    if not isinstance(sessions, list):
        raise AssertionError(f"sessions response must be a list: {sessions}")
    if not any(session.get("id") == ctx.session_id for session in sessions if isinstance(session, dict)):
        raise AssertionError(f"sessions response must include smoke session {ctx.session_id}: {sessions}")
    deleted = ctx.api.delete(public_path("deleteSession", {"user_id": ctx.user_id, "session_id": ctx.session_id}))
    if "message" not in deleted:
        raise AssertionError(f"delete session response malformed: {deleted}")


def assert_mapping(value: Any, label: str) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise AssertionError(f"{label} must be object, got {value!r}")
    return value


def assert_admin_gated_public_error(error_response: dict[str, Any], label: str) -> None:
    status = int(error_response.get("status") or 0)
    if status not in {401, 403}:
        raise AssertionError(f"{label} must be admin-gated with 401/403, got {error_response!r}")
    assert_mapping(error_response.get("json"), f"{label} error")


def assert_ai_worker_health(ai_health: dict[str, Any], *, require_vector: bool) -> None:
    status = str(ai_health.get("status") or "").strip().lower()
    if status == "ok":
        return
    if not require_vector and status == "degraded" and _bool_value(ai_health.get("embedding_model_ready")) is False:
        return
    expected = "ok" if require_vector else "ok or embedding-only degraded"
    raise AssertionError(f"ai-worker internal health: expected {expected}, got {ai_health!r}")


def assert_text(value: Any, label: str) -> str:
    text = str(value or "").strip()
    if not text:
        raise AssertionError(f"{label} must be non-empty")
    return text


def assert_equal(actual: Any, expected: Any, label: str) -> None:
    if actual != expected:
        raise AssertionError(f"{label}: expected {expected!r}, got {actual!r}")


def field(mapping: dict[str, Any], *keys: str) -> Any:
    for key in keys:
        if key in mapping:
            return mapping[key]
    return None


def camel_alias(snake_case: str) -> str:
    parts = snake_case.split("_")
    return parts[0] + "".join(part.title() for part in parts[1:])


def _bool_value(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return value != 0
    if isinstance(value, str):
        normalized = value.strip().lower()
        if normalized in {"true", "1", "yes", "y", "on", "correct"}:
            return True
        if normalized in {"false", "0", "no", "n", "off", "incorrect", ""}:
            return False
    return bool(value)


def _float_value(value: Any, default: float = 0.0) -> float:
    if value is None:
        return default
    try:
        return float(value)
    except (TypeError, ValueError):
        return default


def assert_sse_events(body: str, expected_events: list[str]) -> None:
    missing = [event for event in expected_events if f"event:{event}" not in body]
    if missing:
        raise AssertionError(f"SSE response missing events {missing}: {body}")


def _truthy(value: str) -> bool:
    return value.strip().lower() in {"1", "true", "yes", "on"}


if __name__ == "__main__":
    raise SystemExit(main())
