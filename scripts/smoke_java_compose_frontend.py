from __future__ import annotations

import json
import os
import sys
import threading
import time
from base64 import b64encode
from http.cookiejar import CookieJar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import quote
from urllib.request import HTTPCookieProcessor, Request, build_opener, urlopen


ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from contracts.generated.python.runtime import (  # noqa: E402
    LANGSMITH_HEALTH_STATUSES,
    MODEL_SWITCHING_STATUSES,
    PRACTICE_ATTEMPT_ANALYSIS_STATUSES,
    ai_task_exchange,
    ai_task_routing_key,
    build_public_service_api_path,
    build_public_service_api_request,
)


DEFAULT_FRONTEND_BASE_URL = "http://127.0.0.1:3001"
DEFAULT_RABBITMQ_MANAGEMENT_BASE = "http://127.0.0.1:15672/api"
DEFAULT_RABBITMQ_USER = "guest"
DEFAULT_RABBITMQ_PASSWORD = "guest"
DEFAULT_FIXTURE_HOST = "host.docker.internal"
FIXTURE_TEXT = (
    "HTTP 是应用层协议，采用请求响应模型。客户端发送请求，服务端返回状态码、响应头和响应体。"
    "这段文本用于 H5 compose Java gateway cutover smoke 测试，必须足够长以通过 knowledge-service "
    "URL ingest 的最小正文校验，并能写入 kb_chunk。"
)


class SmokeFailure(RuntimeError):
    pass


class FixtureHandler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:  # noqa: N802 - stdlib handler API
        if self.path != "/fixture":
            self.send_response(404)
            self.end_headers()
            return
        body = (
            "<html><head><title>Compose H5 HTTP Fixture</title></head><body>"
            f"<article>{FIXTURE_TEXT}</article>"
            "</body></html>"
        ).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, _format: str, *_args: object) -> None:
        return


class FrontendApiClient:
    def __init__(self, base_url: str, *, timeout: float) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self.cookie_jar = CookieJar()
        self.opener = build_opener(HTTPCookieProcessor(self.cookie_jar))

    def request_operation(
            self,
            operation_id: str,
            *,
            params: dict[str, str] | None = None,
            query: dict[str, object] | None = None,
            body: dict[str, object] | None = None,
    ) -> object:
        operation = build_public_service_api_request(operation_id, params=params, query=query, body=body)
        status, payload = self.request_json(
            str(operation["method"]),
            str(operation["path"]),
            body=operation.get("body") if body is not None else None,
        )
        success_statuses = {int(value) for value in operation.get("success_statuses", [])}
        if status not in success_statuses:
            raise SmokeFailure(
                f"{operation['method']} {operation['path']} returned {status}, "
                f"expected {sorted(success_statuses)}: {payload}"
            )
        return payload

    def request_operation_text(
            self,
            operation_id: str,
            *,
            params: dict[str, str] | None = None,
            query: dict[str, object] | None = None,
            body: dict[str, object] | None = None,
            accept: str = "application/json",
    ) -> tuple[int, str, dict[str, str]]:
        operation = build_public_service_api_request(operation_id, params=params, query=query, body=body)
        return self.request_text(
            str(operation["method"]),
            str(operation["path"]),
            body=operation.get("body") if body is not None else None,
            accept=accept,
        )

    def request_json(
            self,
            method: str,
            path: str,
            *,
            body: object | None = None,
            extra_headers: dict[str, str] | None = None,
    ) -> tuple[int, object]:
        status, response_body, _headers = self.request_text(
            method,
            path,
            body=body,
            accept="application/json",
            extra_headers=extra_headers,
        )
        return status, parse_json_payload(method, f"{self.base_url}{path}", response_body)

    def request_text(
            self,
            method: str,
            path: str,
            *,
            body: object | None = None,
            accept: str,
            extra_headers: dict[str, str] | None = None,
    ) -> tuple[int, str, dict[str, str]]:
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers = {"Accept": accept}
        if extra_headers:
            headers.update(extra_headers)
        if data is not None:
            headers["Content-Type"] = "application/json"
        url = f"{self.base_url}{path}"
        request = Request(url, method=method, data=data, headers=headers)
        try:
            with self.opener.open(request, timeout=self.timeout) as response:
                response_body = response.read().decode("utf-8", errors="replace")
                return response.status, response_body, dict(response.headers)
        except HTTPError as exc:
            response_body = exc.read().decode("utf-8", errors="replace")
            return exc.code, response_body, dict(exc.headers)
        except URLError as exc:
            raise SmokeFailure(f"{method} {url} failed: {exc}") from exc

    def request_multipart_operation(
            self,
            operation_id: str,
            *,
            fields: dict[str, str],
            file_field: str,
            filename: str,
            file_content_type: str,
            file_bytes: bytes,
    ) -> object:
        operation = build_public_service_api_request(operation_id)
        boundary = f"compose-h5-smoke-{int(time.time() * 1000)}"
        body = encode_multipart_form_data(
            boundary,
            fields=fields,
            file_field=file_field,
            filename=filename,
            file_content_type=file_content_type,
            file_bytes=file_bytes,
        )
        status, response_body, _headers = self.request_raw(
            str(operation["method"]),
            str(operation["path"]),
            body=body,
            headers={
                "Accept": "application/json",
                "Content-Type": f"multipart/form-data; boundary={boundary}",
            },
        )
        payload = parse_json_payload(str(operation["method"]), f"{self.base_url}{operation['path']}", response_body)
        success_statuses = {int(value) for value in operation.get("success_statuses", [])}
        if status not in success_statuses:
            raise SmokeFailure(
                f"{operation['method']} {operation['path']} returned {status}, "
                f"expected {sorted(success_statuses)}: {payload}"
            )
        return payload

    def request_raw(
            self,
            method: str,
            path: str,
            *,
            body: bytes | None,
            headers: dict[str, str],
    ) -> tuple[int, str, dict[str, str]]:
        url = f"{self.base_url}{path}"
        request = Request(url, method=method, data=body, headers=headers)
        try:
            with self.opener.open(request, timeout=self.timeout) as response:
                response_body = response.read().decode("utf-8", errors="replace")
                return response.status, response_body, dict(response.headers)
        except HTTPError as exc:
            response_body = exc.read().decode("utf-8", errors="replace")
            return exc.code, response_body, dict(exc.headers)
        except URLError as exc:
            raise SmokeFailure(f"{method} {url} failed: {exc}") from exc


def parse_json_payload(method: str, url: str, body: str) -> object:
    if not body.strip():
        return {}
    try:
        return json.loads(body)
    except json.JSONDecodeError as exc:
        raise SmokeFailure(f"{method} {url} returned invalid JSON: {body[:300]}") from exc


def request_operation_error(
        client: FrontendApiClient,
        operation_id: str,
        *,
        params: dict[str, str] | None = None,
        query: dict[str, object] | None = None,
        body: dict[str, object] | None = None,
) -> tuple[int, object]:
    operation = build_public_service_api_request(operation_id, params=params, query=query, body=body)
    status, payload = client.request_json(
        str(operation["method"]),
        str(operation["path"]),
        body=operation.get("body") if body is not None else None,
    )
    success_statuses = {int(value) for value in operation.get("success_statuses", [])}
    if status in success_statuses:
        raise SmokeFailure(
            f"{operation['method']} {operation['path']} unexpectedly succeeded for admin-gated public operation"
        )
    return status, payload


def assert_admin_gated_public_error(status: int, payload: object, label: str) -> None:
    if status not in {401, 403}:
        raise SmokeFailure(f"{label} must be admin-gated with 401/403, got {status}: {payload}")


def request_text(method: str, url: str, *, timeout: float) -> tuple[int, str, dict[str, str]]:
    request = Request(url, method=method, headers={"Accept": "application/json,text/html"})
    try:
        with urlopen(request, timeout=timeout) as response:
            return response.status, response.read().decode("utf-8", errors="replace"), dict(response.headers)
    except HTTPError as exc:
        return exc.code, exc.read().decode("utf-8", errors="replace"), dict(exc.headers)
    except URLError as exc:
        raise SmokeFailure(f"{method} {url} failed: {exc}") from exc


def wait_for_frontend(base_url: str, *, timeout_seconds: float, request_timeout: float) -> None:
    deadline = time.monotonic() + max(0.0, timeout_seconds)
    last_error = ""
    login_url = f"{base_url.rstrip('/')}/login"
    while time.monotonic() <= deadline:
        try:
            status, body, _headers = request_text("GET", login_url, timeout=request_timeout)
            if status == 200 and "<html" in body.lower():
                return
            last_error = f"unexpected {status}: {body[:200]}"
        except SmokeFailure as exc:
            last_error = str(exc)
        time.sleep(1.0)
    raise SmokeFailure(f"frontend did not become ready at {login_url}: {last_error}")


def assert_java_gateway_rewrite(base_url: str, *, request_timeout: float) -> None:
    path = build_public_service_api_path("me")
    url = f"{base_url.rstrip('/')}{path}"
    status, body, headers = request_text("GET", url, timeout=request_timeout)
    if status != 401:
        raise SmokeFailure(f"GET {url} returned {status}, expected Java gateway auth 401: {body[:300]}")
    content_type = str(headers.get("content-type") or headers.get("Content-Type") or "")
    if "application/json" not in content_type.lower():
        raise SmokeFailure(f"GET {url} did not return JSON from gateway: content-type={content_type!r}")
    try:
        payload = json.loads(body)
    except json.JSONDecodeError as exc:
        raise SmokeFailure(f"GET {url} returned invalid JSON: {body[:300]}") from exc
    if payload.get("reason") != "unauthorized" or payload.get("code") != "unauthorized":
        raise SmokeFailure(f"GET {url} did not return Java gateway unauthorized envelope: {payload}")


def assert_bearer_auth_proxy(base_url: str, *, request_timeout: float) -> None:
    suffix = str(int(time.time() * 1000))
    refresh_client = FrontendApiClient(base_url, timeout=request_timeout)
    login = refresh_client.request_operation(
        "wechatMiniLogin",
        body={
            "code": f"compose-frontend-bearer-refresh-{suffix}",
            "display_name": "Java Compose Frontend Bearer Smoke",
        },
    )
    user_id = auth_envelope_user_id(login, "compose frontend wechatMiniLogin bearer")
    access_token = str(field(login, "access_token", "accessToken") or "").strip()
    refresh_token = str(field(login, "refresh_token", "refreshToken") or "").strip()
    if not access_token or not refresh_token:
        raise SmokeFailure(f"compose frontend wechatMiniLogin did not return bearer tokens: {login}")

    me_operation = build_public_service_api_request("me")
    me_status, me_payload = refresh_client.request_json(
        str(me_operation["method"]),
        str(me_operation["path"]),
        extra_headers={"Authorization": f"Bearer {access_token}"},
    )
    if me_status != 200:
        raise SmokeFailure(f"compose frontend bearer /auth/me returned {me_status}: {me_payload}")
    bearer_me_user = me_payload.get("user") if isinstance(me_payload, dict) else None
    if not isinstance(bearer_me_user, dict) or bearer_me_user.get("id") != user_id:
        raise SmokeFailure(f"compose frontend bearer /auth/me returned the wrong user: {me_payload}")

    refresh_operation = build_public_service_api_request("refresh")
    refreshed_status, refreshed = refresh_client.request_json(
        str(refresh_operation["method"]),
        str(refresh_operation["path"]),
        extra_headers={"Authorization": f"Bearer {refresh_token}"},
    )
    if refreshed_status != 200:
        raise SmokeFailure(f"compose frontend bearer refresh returned {refreshed_status}: {refreshed}")
    refreshed_user_id = auth_envelope_user_id(refreshed, "compose frontend bearer refresh")
    if refreshed_user_id != user_id:
        raise SmokeFailure(f"compose frontend bearer refresh changed authenticated user: {refreshed}")
    rotated_refresh_token = str(field(refreshed, "refresh_token", "refreshToken") or "").strip()
    if not rotated_refresh_token or rotated_refresh_token == refresh_token:
        raise SmokeFailure(f"compose frontend bearer refresh did not rotate refresh token: {refreshed}")
    refreshed_me = refresh_client.request_operation("me")
    refreshed_me_user = refreshed_me.get("user") if isinstance(refreshed_me, dict) else None
    if not isinstance(refreshed_me_user, dict) or refreshed_me_user.get("id") != user_id:
        raise SmokeFailure(f"compose frontend bearer refresh cookie session did not survive /auth/me: {refreshed_me}")

    logout_client = FrontendApiClient(base_url, timeout=request_timeout)
    logout_login = logout_client.request_operation(
        "wechatMiniLogin",
        body={
            "code": f"compose-frontend-bearer-logout-{suffix}",
            "display_name": "Java Compose Frontend Bearer Logout Smoke",
        },
    )
    logout_refresh_token = str(field(logout_login, "refresh_token", "refreshToken") or "").strip()
    if not logout_refresh_token:
        raise SmokeFailure(f"compose frontend bearer logout fixture did not return refresh_token: {logout_login}")
    logout_operation = build_public_service_api_request("logout")
    logout_status, logout_payload = logout_client.request_json(
        str(logout_operation["method"]),
        str(logout_operation["path"]),
        extra_headers={"Authorization": f"Bearer {logout_refresh_token}"},
    )
    if logout_status != 200 or not isinstance(logout_payload, dict) or "message" not in logout_payload:
        raise SmokeFailure(f"compose frontend bearer logout returned malformed response: {logout_status} {logout_payload}")

    mini_refresh_operation = build_public_service_api_request(
        "wechatMiniRefresh",
        body={"refresh_token": logout_refresh_token},
    )
    reused_status, reused_payload = logout_client.request_json(
        str(mini_refresh_operation["method"]),
        str(mini_refresh_operation["path"]),
        body=mini_refresh_operation.get("body"),
    )
    if reused_status != 401:
        raise SmokeFailure(
            "compose frontend bearer logout did not revoke refresh token: "
            f"{reused_status} {reused_payload}"
        )


def assert_auth_refresh_login_logout_proxy(base_url: str, *, request_timeout: float) -> None:
    client = FrontendApiClient(base_url, timeout=request_timeout)
    suffix = str(int(time.time() * 1000))
    code_email = f"java-compose-frontend-code+{suffix}@example.com"
    code_registered = client.request_operation("sendRegisterCode", body={"email": code_email})
    if not isinstance(code_registered, dict):
        raise SmokeFailure(f"compose frontend sendRegisterCode returned a non-object response: {code_registered}")
    first_resend_after = int(field(code_registered, "resend_after_seconds", "resendAfterSeconds") or 0)
    first_retry_after = int(field(code_registered, "retry_after_seconds", "retryAfterSeconds") or 0)
    if first_resend_after <= 0 or first_retry_after != first_resend_after:
        raise SmokeFailure(f"compose frontend sendRegisterCode did not expose mirrored cooldown: {code_registered}")

    code_retry = client.request_operation("sendRegisterCode", body={"email": code_email})
    if not isinstance(code_retry, dict):
        raise SmokeFailure(f"compose frontend sendRegisterCode retry returned a non-object response: {code_retry}")
    retry_resend_after = int(field(code_retry, "resend_after_seconds", "resendAfterSeconds") or 0)
    retry_retry_after = int(field(code_retry, "retry_after_seconds", "retryAfterSeconds") or 0)
    if retry_resend_after <= 0 or retry_resend_after > first_resend_after or retry_retry_after != retry_resend_after:
        raise SmokeFailure(f"compose frontend sendRegisterCode retry did not preserve cooldown semantics: {code_retry}")

    code_completed = client.request_operation(
        "completeRegister",
        body={
            "email": code_email,
            "code": "123456",
            "password": "SmokeTest123!",
            "display_name": "Java Compose Frontend Code Smoke",
        },
    )
    code_user_id = auth_envelope_user_id(code_completed, "compose frontend completeRegister")
    code_me = client.request_operation("me")
    code_me_user = code_me.get("user") if isinstance(code_me, dict) else None
    if not isinstance(code_me_user, dict) or code_me_user.get("id") != code_user_id:
        raise SmokeFailure(f"compose frontend completeRegister cookie session did not round-trip through /auth/me: {code_me}")
    code_logout = client.request_operation("logout")
    if not isinstance(code_logout, dict) or "message" not in code_logout:
        raise SmokeFailure(f"compose frontend logout after completeRegister returned malformed response: {code_logout}")

    email = f"java-compose-frontend-auth+{suffix}@example.com"
    password = "SmokeTest123!"
    registered = client.request_operation(
        "legacyRegister",
        body={
            "email": email,
            "password": password,
            "display_name": "Java Compose Frontend Auth Smoke",
        },
    )
    user_id = auth_envelope_user_id(registered, "compose frontend legacyRegister auth lifecycle")

    refreshed = client.request_operation("refresh")
    refreshed_user_id = auth_envelope_user_id(refreshed, "compose frontend refresh")
    if refreshed_user_id != user_id:
        raise SmokeFailure(f"compose frontend refresh changed authenticated user: {refreshed}")

    refreshed_me = client.request_operation("me")
    refreshed_me_user = refreshed_me.get("user") if isinstance(refreshed_me, dict) else None
    if not isinstance(refreshed_me_user, dict) or refreshed_me_user.get("id") != user_id:
        raise SmokeFailure(f"compose frontend refresh cookie session did not survive /auth/me: {refreshed_me}")

    logged_out = client.request_operation("logout")
    if not isinstance(logged_out, dict) or "message" not in logged_out:
        raise SmokeFailure(f"compose frontend logout returned malformed response: {logged_out}")
    me_path = build_public_service_api_path("me")
    me_status, me_body, _headers = client.request_text("GET", me_path, accept="application/json")
    if me_status != 401:
        raise SmokeFailure(f"compose frontend logout did not clear /auth/me session: {me_status} {me_body[:300]}")
    me_payload = parse_json_payload("GET", f"{client.base_url}{me_path}", me_body)
    if not isinstance(me_payload, dict) or me_payload.get("reason") != "unauthorized":
        raise SmokeFailure(f"compose frontend logout returned malformed unauthorized envelope: {me_payload}")

    logged_in = client.request_operation("login", body={"email": email, "password": password})
    logged_in_user_id = auth_envelope_user_id(logged_in, "compose frontend login")
    if logged_in_user_id != user_id:
        raise SmokeFailure(f"compose frontend login returned a different user after logout: {logged_in}")
    login_me = client.request_operation("me")
    login_me_user = login_me.get("user") if isinstance(login_me, dict) else None
    if not isinstance(login_me_user, dict) or login_me_user.get("id") != user_id:
        raise SmokeFailure(f"compose frontend login cookie session did not round-trip through /auth/me: {login_me}")

    new_password = "SmokeTest456!"
    changed = client.request_operation(
        "changePassword",
        body={"current_password": password, "new_password": new_password},
    )
    changed_user_id = auth_envelope_user_id(changed, "compose frontend changePassword")
    if changed_user_id != user_id:
        raise SmokeFailure(f"compose frontend changePassword returned a different user: {changed}")
    changed_me = client.request_operation("me")
    changed_me_user = changed_me.get("user") if isinstance(changed_me, dict) else None
    if not isinstance(changed_me_user, dict) or changed_me_user.get("id") != user_id:
        raise SmokeFailure(f"compose frontend changePassword cookie session did not survive /auth/me: {changed_me}")

    logged_out_after_change = client.request_operation("logout")
    if not isinstance(logged_out_after_change, dict) or "message" not in logged_out_after_change:
        raise SmokeFailure(
            f"compose frontend logout after changePassword returned malformed response: {logged_out_after_change}"
        )

    login_operation = build_public_service_api_request("login", body={"email": email, "password": password})
    old_password_status, old_password_payload = client.request_json(
        str(login_operation["method"]),
        str(login_operation["path"]),
        body=login_operation.get("body"),
    )
    if old_password_status != 401:
        raise SmokeFailure(
            "compose frontend changePassword did not revoke the old password credential: "
            f"{old_password_status} {old_password_payload}"
        )

    new_login = client.request_operation("login", body={"email": email, "password": new_password})
    new_login_user_id = auth_envelope_user_id(new_login, "compose frontend login after changePassword")
    if new_login_user_id != user_id:
        raise SmokeFailure(f"compose frontend login after changePassword returned a different user: {new_login}")

    final_logout = client.request_operation("logout")
    if not isinstance(final_logout, dict) or "message" not in final_logout:
        raise SmokeFailure(f"compose frontend final logout returned malformed response: {final_logout}")


def auth_envelope_user_id(payload: object, label: str) -> str:
    user = payload.get("user") if isinstance(payload, dict) else None
    if not isinstance(user, dict):
        raise SmokeFailure(f"{label} did not return an auth envelope: {payload}")
    user_id = str(user.get("id") or "").strip()
    if not user_id:
        raise SmokeFailure(f"{label} did not return user.id: {payload}")
    return user_id


def assert_authenticated_frontend_proxy(base_url: str, *, request_timeout: float) -> None:
    client = FrontendApiClient(base_url, timeout=request_timeout)
    suffix = str(int(time.time() * 1000))
    registered = client.request_operation(
        "legacyRegister",
        body={
            "email": f"java-compose-frontend+{suffix}@example.com",
            "password": "SmokeTest123!",
            "display_name": "Java Compose Frontend Smoke",
        },
    )
    if not isinstance(registered, dict) or not isinstance(registered.get("user"), dict):
        raise SmokeFailure(f"compose frontend legacyRegister did not return an auth envelope: {registered}")
    user_id = str(registered["user"].get("id") or "").strip()
    if not user_id:
        raise SmokeFailure(f"compose frontend legacyRegister did not return user.id: {registered}")

    cookie_names = {cookie.name for cookie in client.cookie_jar}
    if "la_access_token" not in cookie_names:
        raise SmokeFailure(f"compose frontend legacyRegister did not preserve auth cookies: {sorted(cookie_names)}")

    me = client.request_operation("me")
    me_user = me.get("user") if isinstance(me, dict) else None
    if not isinstance(me_user, dict) or me_user.get("id") != user_id:
        raise SmokeFailure(f"compose frontend cookie session did not round-trip through /auth/me: {me}")

    assert_spoofed_authenticated_user_header_proxy(client, user_id=user_id, suffix=suffix)
    assert_profile_and_settings_proxy(client, user_id=user_id, suffix=suffix)

    notebooks = client.request_operation("listNotebooks")
    if not isinstance(notebooks, list) or not notebooks:
        raise SmokeFailure(f"compose frontend authenticated notebook proxy returned no notebooks: {notebooks}")
    if not any(isinstance(item, dict) and item.get("id") == "data-structure" for item in notebooks):
        raise SmokeFailure(f"compose frontend notebook proxy missed the default notebook: {notebooks}")
    assert_subjects_legacy_alias_proxy(client)
    assert_admin_gated_public_notebook_mutations(client, suffix=suffix)

    sse_session_id = f"compose-frontend-sse-{suffix}"
    sse_client_request_id = f"compose-frontend-sse-{suffix}"
    request_chat_sse(
        client,
        user_id=user_id,
        session_id=sse_session_id,
        client_request_id=sse_client_request_id,
        question="1+1等于几",
    )
    duplicate_sse_session_id = f"compose-frontend-sse-retry-{suffix}"
    duplicate_sse_body = request_chat_sse(
        client,
        user_id=user_id,
        session_id=duplicate_sse_session_id,
        client_request_id=sse_client_request_id,
        question="1+2等于几",
    )
    if sse_session_id not in duplicate_sse_body or duplicate_sse_session_id in duplicate_sse_body:
        raise SmokeFailure(
            "compose frontend /api/chat duplicate client_request_id did not reuse the original durable session: "
            f"{duplicate_sse_body}"
        )

    sync_session_id = f"compose-frontend-sync-{suffix}"
    sync_client_request_id = f"compose-frontend-sync-{suffix}"
    request_chat_sync(
        client,
        user_id=user_id,
        session_id=sync_session_id,
        client_request_id=sync_client_request_id,
        question="1+1等于几",
    )
    duplicate_sync_session_id = f"compose-frontend-sync-retry-{suffix}"
    request_chat_sync(
        client,
        user_id=user_id,
        session_id=duplicate_sync_session_id,
        expected_session_id=sync_session_id,
        client_request_id=sync_client_request_id,
        question="1+2等于几",
    )
    assert_session_read_model(
        client,
        user_id=user_id,
        expected_session_ids=[sse_session_id, sync_session_id],
        absent_session_ids=[duplicate_sse_session_id, duplicate_sync_session_id],
    )
    deleted = client.request_operation(
        "deleteSession",
        params={"user_id": user_id, "session_id": sync_session_id},
    )
    if not isinstance(deleted, dict) or "message" not in deleted:
        raise SmokeFailure(f"compose frontend deleteSession returned malformed response: {deleted}")
    assert_session_read_model(
        client,
        user_id=user_id,
        expected_session_ids=[sse_session_id],
        absent_session_ids=[sync_session_id, duplicate_sse_session_id, duplicate_sync_session_id],
    )
    assert_forced_pending_polling_proxy(client, user_id=user_id, suffix=suffix)
    assert_chat_routed_practice_generation_proxy(client, user_id=user_id, suffix=suffix)
    assert_practice_dashboard_projection(client, user_id=user_id, suffix=suffix)


def assert_spoofed_authenticated_user_header_proxy(client: FrontendApiClient, *, user_id: str, suffix: str) -> None:
    success_operation = build_public_service_api_request(
        "chatSync",
        body={
            "user_id": user_id,
            "session_id": f"compose-frontend-spoofed-header-{suffix}",
            "subject_id": "data-structure",
            "question": "1+1等于几",
            "allow_web": False,
            "client_request_id": f"compose-frontend-spoofed-header-{suffix}",
        },
    )
    success_status, success_payload = client.request_json(
        str(success_operation["method"]),
        str(success_operation["path"]),
        body=success_operation.get("body"),
        extra_headers={"X-Authenticated-User-ID": "spoofed-user"},
    )
    if success_status != 200:
        raise SmokeFailure(
            f"compose frontend spoofed authenticated user header was not replaced by gateway: "
            f"{success_status} {success_payload}"
        )
    if not isinstance(success_payload, dict) or success_payload.get("status") != "completed":
        raise SmokeFailure(f"compose frontend spoofed authenticated user header returned malformed chat: {success_payload}")
    if str(success_payload.get("final_answer") or "") != "2":
        raise SmokeFailure(f"compose frontend spoofed authenticated user header did not preserve simple fact: {success_payload}")

    mismatch_operation = build_public_service_api_request(
        "chatSync",
        body={
            "user_id": "spoofed-user",
            "session_id": f"compose-frontend-spoofed-header-mismatch-{suffix}",
            "subject_id": "data-structure",
            "question": "1+1等于几",
            "allow_web": False,
            "client_request_id": f"compose-frontend-spoofed-header-mismatch-{suffix}",
        },
    )
    mismatch_status, mismatch_payload = client.request_json(
        str(mismatch_operation["method"]),
        str(mismatch_operation["path"]),
        body=mismatch_operation.get("body"),
        extra_headers={"X-Authenticated-User-ID": "spoofed-user"},
    )
    if mismatch_status != 403:
        raise SmokeFailure(
            f"compose frontend spoofed authenticated user header allowed impersonation: "
            f"{mismatch_status} {mismatch_payload}"
        )
    if not isinstance(mismatch_payload, dict) or mismatch_payload.get("reason") != "user_mismatch":
        raise SmokeFailure(f"compose frontend spoofed authenticated user header returned wrong error: {mismatch_payload}")


def assert_subjects_legacy_alias_proxy(client: FrontendApiClient) -> None:
    subjects = client.request_operation("listSubjects")
    if not isinstance(subjects, list) or not subjects:
        raise SmokeFailure(f"compose frontend legacy subject alias returned no subjects: {subjects}")
    if not any(isinstance(item, dict) and item.get("id") == "data-structure" for item in subjects):
        raise SmokeFailure(f"compose frontend legacy subject alias missed the default subject: {subjects}")

    subject = client.request_operation("getSubject", params={"subject_id": "data-structure"})
    if not isinstance(subject, dict) or subject.get("id") != "data-structure":
        raise SmokeFailure(f"compose frontend legacy getSubject alias returned the wrong subject: {subject}")

    status = client.request_operation("subjectKnowledgeStatus", params={"subject_id": "data-structure"})
    if not isinstance(status, dict) or field(status, "subject_id", "subjectId") != "data-structure":
        raise SmokeFailure(f"compose frontend legacy subjectKnowledgeStatus alias returned the wrong subject: {status}")


def assert_profile_and_settings_proxy(client: FrontendApiClient, *, user_id: str, suffix: str) -> None:
    profile = client.request_operation("getUserProfile", params={"user_id": user_id})
    if not isinstance(profile, dict) or field(profile, "user_id", "userId") != user_id:
        raise SmokeFailure(f"compose frontend profile proxy returned the wrong user: {profile}")

    mismatch_user_id = f"compose-profile-mismatch-{suffix}"
    mismatch_path = build_public_service_api_path("getUserProfile", {"user_id": mismatch_user_id})
    mismatch_status, mismatch_body, _headers = client.request_text(
        "GET",
        mismatch_path,
        accept="application/json",
    )
    if mismatch_status != 403:
        raise SmokeFailure(
            f"compose frontend profile proxy allowed mismatched user_id {mismatch_user_id}: "
            f"{mismatch_status} {mismatch_body[:300]}"
        )
    mismatch_payload = parse_json_payload("GET", f"{client.base_url}{mismatch_path}", mismatch_body)
    if not isinstance(mismatch_payload, dict) or mismatch_payload.get("reason") != "forbidden":
        raise SmokeFailure(f"compose frontend profile proxy returned malformed forbidden envelope: {mismatch_payload}")

    updated_profile = client.request_operation(
        "updateUserProfile",
        params={"user_id": user_id},
        body={
            "display_name": "Java Compose Frontend Smoke Updated",
            "agent_style_name": "Compose Smoke Coach",
            "agent_style_prompt": "Keep compose frontend smoke answers concise.",
            "onboarding_completed": True,
        },
    )
    if not isinstance(updated_profile, dict):
        raise SmokeFailure(f"compose frontend updateUserProfile returned a non-object response: {updated_profile}")
    if field(updated_profile, "agent_style_name", "agentStyleName") != "Compose Smoke Coach":
        raise SmokeFailure(f"compose frontend profile update did not persist agent_style_name: {updated_profile}")
    if field(updated_profile, "onboarding_completed", "onboardingCompleted") is not True:
        raise SmokeFailure(f"compose frontend profile update did not persist onboarding_completed: {updated_profile}")

    settings = client.request_operation("getModelSettings")
    if not isinstance(settings, dict):
        raise SmokeFailure(f"compose frontend getModelSettings returned a non-object response: {settings}")
    current_model = str(field(settings, "current_model", "currentModel") or "").strip()
    if not current_model:
        raise SmokeFailure(f"compose frontend getModelSettings did not expose current_model: {settings}")
    available_models = field(settings, "available_models", "availableModels")
    if not isinstance(available_models, list) or not available_models:
        raise SmokeFailure(f"compose frontend getModelSettings did not expose available_models: {settings}")
    switching_status = str(field(settings, "model_switching_status", "modelSwitchingStatus") or "").strip()
    if switching_status not in set(MODEL_SWITCHING_STATUSES.values()):
        raise SmokeFailure(
            f"compose frontend getModelSettings did not expose generated model_switching_status enum: {settings}"
        )

    health = client.request_operation("modelHealth", query={"chat_model": current_model})
    if not isinstance(health, dict):
        raise SmokeFailure(f"compose frontend modelHealth returned a non-object response: {health}")
    if field(health, "chat_model", "chatModel") != current_model:
        raise SmokeFailure(f"compose frontend modelHealth did not reflect requested chat_model {current_model}: {health}")
    if field(health, "chat_model_ok", "chatModelOk") is None:
        raise SmokeFailure(f"compose frontend modelHealth did not expose chat_model_ok: {health}")
    health_switching_status = str(field(health, "model_switching_status", "modelSwitchingStatus") or "").strip()
    if health_switching_status not in set(MODEL_SWITCHING_STATUSES.values()):
        raise SmokeFailure(
            f"compose frontend modelHealth did not expose generated model_switching_status enum: {health}"
        )
    for capability in ("supports_tool_calling", "supports_structured_output"):
        if field(health, capability, camel_alias(capability)) is None:
            raise SmokeFailure(f"compose frontend modelHealth missing {capability}: {health}")

    update_status, update_payload = request_operation_error(
        client,
        "updateModelSettings",
        body={"chat_model": current_model},
    )
    assert_admin_gated_public_error(
        update_status,
        update_payload,
        "compose frontend updateModelSettings",
    )

    langsmith = client.request_operation("langsmithHealth")
    if not isinstance(langsmith, dict):
        raise SmokeFailure(f"compose frontend langsmithHealth returned a non-object response: {langsmith}")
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
            raise SmokeFailure(f"compose frontend langsmithHealth missing {required_field}: {langsmith}")
    langsmith_status = str(field(langsmith, "status") or "").strip()
    if langsmith_status not in set(LANGSMITH_HEALTH_STATUSES.values()):
        raise SmokeFailure(
            f"compose frontend settings LangSmith health must expose generated status enum: {langsmith}"
        )
    if "api_key" in json.dumps(langsmith, ensure_ascii=False).lower().replace("has_api_key", ""):
        raise SmokeFailure(f"compose frontend langsmithHealth leaked raw API key material: {langsmith}")


def assert_practice_dashboard_projection(client: FrontendApiClient, *, user_id: str, suffix: str) -> None:
    session_id = f"compose-frontend-practice-{suffix}"
    subject_id = "data-structure"
    recommendations = client.request_operation(
        "practiceRecommendations",
        params={"user_id": user_id},
        query={"subject_id": subject_id, "limit": 2},
    )
    if not isinstance(recommendations, dict):
        raise SmokeFailure(f"compose frontend practiceRecommendations returned a non-object response: {recommendations}")
    if field(recommendations, "subject_id", "subjectId") != subject_id:
        raise SmokeFailure(f"compose frontend practiceRecommendations returned the wrong subject: {recommendations}")
    recommendation_items = field(recommendations, "items")
    if not isinstance(recommendation_items, list) or not recommendation_items:
        raise SmokeFailure(f"compose frontend practiceRecommendations returned no items: {recommendations}")

    pack = client.request_operation(
        "createPracticePack",
        body={
            "user_id": user_id,
            "session_id": session_id,
            "subject_id": subject_id,
            "request_text": "生成一道栈的选择题",
            "client_request_id": f"compose-frontend-practice-pack-{suffix}",
        },
    )
    if not isinstance(pack, dict):
        raise SmokeFailure(f"compose frontend createPracticePack returned a non-object response: {pack}")
    items = pack.get("items")
    if not isinstance(items, list) or not items or not isinstance(items[0], dict):
        raise SmokeFailure(f"compose frontend createPracticePack did not return quiz items: {pack}")
    first_item = items[0]
    selected_option = str(field(first_item, "correct_option", "correctOption") or "A")
    knowledge_point = str(field(first_item, "knowledge_point", "knowledgePoint") or "").strip()
    if not knowledge_point:
        raise SmokeFailure(f"compose frontend practice item did not include knowledge_point: {first_item}")

    attempt_id = f"compose-frontend-practice-attempt-{suffix}"
    attempt = client.request_operation(
        "submitPracticeAttempt",
        body={
            "user_id": user_id,
            "session_id": session_id,
            "subject_id": subject_id,
            "quiz_item": first_item,
            "selected_option": selected_option,
            "client_request_id": attempt_id,
        },
    )
    if not isinstance(attempt, dict):
        raise SmokeFailure(f"compose frontend submitPracticeAttempt returned a non-object response: {attempt}")
    if not str(field(attempt, "analysis_status", "analysisStatus") or ""):
        raise SmokeFailure(f"compose frontend submitPracticeAttempt did not include analysis_status: {attempt}")

    duplicate_attempt = client.request_operation(
        "submitPracticeAttempt",
        body={
            "user_id": user_id,
            "session_id": session_id + "-retry-body-must-not-win",
            "subject_id": subject_id,
            "quiz_item": first_item,
            "selected_option": "B" if selected_option == "A" else "A",
            "client_request_id": attempt_id,
        },
    )
    duplicate_status = str(field(duplicate_attempt, "analysis_status", "analysisStatus") or "")
    if duplicate_status != PRACTICE_ATTEMPT_ANALYSIS_STATUSES["DUPLICATE"]:
        raise SmokeFailure(
            "compose frontend duplicate practice attempt did not reuse client_request_id idempotency: "
            f"{duplicate_attempt}"
        )

    latest_quiz = client.request_operation(
        "latestQuiz",
        params={"user_id": user_id},
        query={"subject_id": subject_id},
    )
    if not isinstance(latest_quiz, dict) or field(latest_quiz, "session_id", "sessionId") != session_id:
        raise SmokeFailure(f"compose frontend latestQuiz did not reflect the generated practice pack: {latest_quiz}")
    wait_for_dashboard_practice_projection(
        client,
        user_id=user_id,
        subject_id=subject_id,
        knowledge_point=knowledge_point,
        timeout_seconds=8.0,
    )


def assert_admin_gated_public_notebook_mutations(client: FrontendApiClient, *, suffix: str) -> None:
    create_body = {
        "name": f"Compose H5 Smoke Notebook {suffix}",
        "icon": "book",
        "description": "Legacy public notebook creation must be admin-gated.",
    }
    update_body = {
        "name": f"Compose H5 Smoke Notebook Updated {suffix}",
        "icon": "layers",
        "description": "Legacy public notebook updates must be admin-gated.",
    }
    checks = [
        ("createNotebook", None, create_body, "compose frontend createNotebook"),
        ("createSubject", None, create_body, "compose frontend createSubject"),
        ("updateNotebook", {"subject_id": "data-structure"}, update_body, "compose frontend updateNotebook"),
        ("updateSubject", {"subject_id": "data-structure"}, update_body, "compose frontend updateSubject"),
        ("deleteNotebook", {"subject_id": "data-structure"}, None, "compose frontend deleteNotebook"),
        ("deleteSubject", {"subject_id": "data-structure"}, None, "compose frontend deleteSubject"),
        (
            "generateNotebookKnowledgeBase",
            {"subject_id": "data-structure"},
            None,
            "compose frontend generateNotebookKnowledgeBase",
        ),
        (
            "generateSubjectKnowledgeBase",
            {"subject_id": "data-structure"},
            None,
            "compose frontend generateSubjectKnowledgeBase",
        ),
    ]
    for operation_id, params, body, label in checks:
        status, payload = request_operation_error(client, operation_id, params=params, body=body)
        assert_admin_gated_public_error(status, payload, label)


def start_fixture_server() -> tuple[ThreadingHTTPServer, str]:
    fixture_server = ThreadingHTTPServer(("0.0.0.0", 0), FixtureHandler)
    threading.Thread(target=fixture_server.serve_forever, daemon=True).start()
    fixture_host = os.getenv("JAVA_STACK_SMOKE_FIXTURE_HOST", DEFAULT_FIXTURE_HOST)
    return fixture_server, f"http://{fixture_host}:{fixture_server.server_port}/fixture"


def encode_multipart_form_data(
        boundary: str,
        *,
        fields: dict[str, str],
        file_field: str,
        filename: str,
        file_content_type: str,
        file_bytes: bytes,
) -> bytes:
    chunks: list[bytes] = []
    for name, value in fields.items():
        chunks.extend([
            f"--{boundary}\r\n".encode("ascii"),
            f'Content-Disposition: form-data; name="{name}"\r\n\r\n'.encode("ascii"),
            str(value).encode("utf-8"),
            b"\r\n",
        ])
    chunks.extend([
        f"--{boundary}\r\n".encode("ascii"),
        (
            f'Content-Disposition: form-data; name="{file_field}"; filename="{filename}"\r\n'
            f"Content-Type: {file_content_type}\r\n\r\n"
        ).encode("ascii"),
        file_bytes,
        b"\r\n",
        f"--{boundary}--\r\n".encode("ascii"),
    ])
    return b"".join(chunks)


def create_pdf_bytes(text: str) -> bytes:
    escaped_text = text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
    stream = f"BT /F1 12 Tf 72 720 Td ({escaped_text}) Tj ET"
    objects = [
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        f"<< /Length {len(stream.encode('latin-1'))} >>\nstream\n{stream}\nendstream",
    ]
    pdf = "%PDF-1.4\n"
    offsets = [0]
    for index, obj in enumerate(objects, start=1):
        offsets.append(len(pdf.encode("latin-1")))
        pdf += f"{index} 0 obj\n{obj}\nendobj\n"
    xref_offset = len(pdf.encode("latin-1"))
    pdf += f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n"
    for offset in offsets[1:]:
        pdf += f"{str(offset).rjust(10, '0')} 00000 n \n"
    pdf += f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n"
    return pdf.encode("latin-1")


def wait_for_dashboard_practice_projection(
        client: FrontendApiClient,
        *,
        user_id: str,
        subject_id: str,
        knowledge_point: str,
        timeout_seconds: float,
) -> None:
    deadline = time.monotonic() + max(1.0, timeout_seconds)
    last_state: dict[str, object] = {}
    while time.monotonic() < deadline:
        memory = client.request_operation("userMemory", params={"user_id": user_id})
        mastery = client.request_operation(
            "knowledgeMastery",
            params={"user_id": user_id},
            query={"subject_id": subject_id, "limit": 25},
        )
        learning_center = client.request_operation(
            "learningCenter",
            params={"user_id": user_id},
            query={"subject_id": subject_id},
        )
        mastery_item = find_mastery_item(mastery, knowledge_point)
        last_state = {"memory": memory, "mastery": mastery, "learning_center": learning_center}
        recent_topics = memory.get("recent_topics") if isinstance(memory, dict) else []
        if (
                mastery_item
                and int(field(mastery_item, "attempt_count", "attemptCount") or 0) >= 1
                and int(field(mastery_item, "correct_count", "correctCount") or 0) >= 1
                and knowledge_point in (recent_topics or [])
                and learning_center_has_concept(learning_center, subject_id, knowledge_point)
        ):
            return
        time.sleep(0.2)
    raise SmokeFailure(
        f"compose frontend dashboard refresh did not project practice attempt {knowledge_point!r}: {last_state}"
    )


def assert_forced_pending_polling_proxy(client: FrontendApiClient, *, user_id: str, suffix: str) -> None:
    session_id = f"compose-frontend-forced-pending-{suffix}"
    client_request_id = f"compose-frontend-forced-pending-{suffix}"
    original_timeout = client.timeout
    pause_ai_request_routing("qaRequest", "JAVA_STACK_QA_REQUEST_QUEUE", timeout=original_timeout)
    try:
        client.timeout = max(client.timeout, 12.0)
        pending = client.request_operation(
            "chatSync",
            body={
                "user_id": user_id,
                "session_id": session_id,
                "subject_id": "data-structure",
                "question": "今天 HTTP 最新版本是什么？",
                "allow_web": True,
                "client_request_id": client_request_id,
            },
        )
        if not isinstance(pending, dict):
            raise SmokeFailure(f"compose frontend forced pending chat returned a non-object response: {pending}")
        if pending.get("status") != "pending":
            raise SmokeFailure(f"compose frontend forced pending chat did not return pending: {pending}")
        if pending.get("question_type") != "realtime_or_fresh" or pending.get("route") != "explain":
            raise SmokeFailure(f"compose frontend forced pending chat kept the wrong route metadata: {pending}")
        job_id = str(field(pending, "job_id", "jobId") or "").strip()
        request_id = str(field(pending, "request_id", "requestId") or job_id).strip()
        if not job_id:
            raise SmokeFailure(f"compose frontend forced pending chat did not expose job_id: {pending}")
        if "retry_after_ms" not in pending:
            raise SmokeFailure(f"compose frontend forced pending chat did not expose retry_after_ms: {pending}")

        publish_forced_failed_ai_result(job_id, request_id, timeout=client.timeout)
        failed = poll_chat_job_until_failed(client, job_id, timeout_seconds=8.0)
        error = failed.get("error") if isinstance(failed, dict) else None
        if not isinstance(error, dict):
            raise SmokeFailure(f"compose frontend forced failed poll did not expose error metadata: {failed}")
        if error.get("code") != "smoke_forced_compose_frontend_failure":
            raise SmokeFailure(f"compose frontend forced failed poll returned the wrong error code: {failed}")
        if error.get("reason") != "smoke_forced_compose_frontend_failure":
            raise SmokeFailure(f"compose frontend forced failed poll returned the wrong error reason: {failed}")
        if field(error, "retryable") is not False:
            raise SmokeFailure(f"compose frontend forced failed poll did not preserve retryable=false: {failed}")
        if field(error, "job_id", "jobId") != job_id:
            raise SmokeFailure(f"compose frontend forced failed poll did not preserve job_id metadata: {failed}")
        if field(error, "request_id", "requestId") != request_id:
            raise SmokeFailure(f"compose frontend forced failed poll did not preserve request_id metadata: {failed}")

        replay = client.request_operation(
            "chatSync",
            body={
                "user_id": user_id,
                "session_id": session_id + "-retry-body-must-not-win",
                "subject_id": "data-structure",
                "question": "这次重试问题体不应该绕过原来的 durable job",
                "allow_web": False,
                "client_request_id": client_request_id,
            },
        )
        if not isinstance(replay, dict) or replay.get("status") != "failed":
            raise SmokeFailure(f"compose frontend duplicate failed pending chat did not replay failed state: {replay}")
        if field(replay, "job_id", "jobId") != job_id:
            raise SmokeFailure(
                "compose frontend duplicate failed pending chat did not reuse the original durable job_id: "
                f"{replay}"
            )
        if field(replay, "request_id", "requestId") != request_id:
            raise SmokeFailure(
                "compose frontend duplicate failed pending chat did not reuse the original durable request_id: "
                f"{replay}"
            )
    finally:
        client.timeout = original_timeout
        resume_ai_request_routing("qaRequest", "JAVA_STACK_QA_REQUEST_QUEUE", timeout=max(original_timeout, 5.0))


def assert_chat_routed_practice_generation_proxy(client: FrontendApiClient, *, user_id: str, suffix: str) -> None:
    session_id = f"compose-frontend-chat-practice-{suffix}"
    original_timeout = client.timeout
    try:
        client.timeout = max(client.timeout, 15.0)
        response = client.request_operation(
            "chatSync",
            body={
                "user_id": user_id,
                "session_id": session_id,
                "subject_id": "data-structure",
                "question": "给我出一道 1+1 的栈练习题",
                "allow_web": False,
                "client_request_id": f"compose-frontend-chat-practice-{suffix}",
            },
        )
    finally:
        client.timeout = original_timeout
    if not isinstance(response, dict):
        raise SmokeFailure(f"compose frontend chat-routed practice_generation returned a non-object response: {response}")
    if response.get("question_type") != "practice_generation":
        raise SmokeFailure(
            "compose frontend chat-routed practice_generation did not preserve question_type: "
            f"{response}"
        )
    if response.get("status") == "pending":
        if response.get("route") != "practice":
            raise SmokeFailure(f"compose frontend pending practice_generation did not preserve route=practice: {response}")
        if "retry_after_ms" not in response:
            raise SmokeFailure(f"compose frontend pending practice_generation did not expose retry_after_ms: {response}")
        job_id = str(field(response, "job_id", "jobId") or "").strip()
        if not job_id:
            raise SmokeFailure(f"compose frontend pending practice_generation did not expose job_id: {response}")
        completed = poll_chat_job_until_completed(client, job_id, timeout_seconds=60.0)
        result = completed.get("response") if isinstance(completed, dict) else None
        context = completed
    elif response.get("status") == "completed":
        result = response
        context = response
    else:
        raise SmokeFailure(f"compose frontend chat-routed practice_generation returned unexpected status: {response}")
    if not isinstance(result, dict):
        raise SmokeFailure(f"compose frontend chat-routed practice_generation completed without response: {context}")
    if result.get("question_type") != "practice_generation" or result.get("route") != "practice":
        raise SmokeFailure(f"compose frontend completed practice_generation kept wrong route metadata: {result}")
    quiz_items = field(result, "quiz_items", "quizItems")
    if not isinstance(quiz_items, list) or not quiz_items:
        raise SmokeFailure(f"compose frontend chat-routed practice_generation did not return quiz_items: {context}")
    quiz_request = field(result, "quiz_request", "quizRequest")
    if not isinstance(quiz_request, dict):
        raise SmokeFailure(f"compose frontend chat-routed practice_generation did not return quiz_request: {result}")
    if field(quiz_request, "subject_id", "subjectId") != "data-structure":
        raise SmokeFailure(f"compose frontend practice_generation quiz_request subject_id drifted: {quiz_request}")
    if field(quiz_request, "notebook_id", "notebookId") != "data-structure":
        raise SmokeFailure(f"compose frontend practice_generation quiz_request notebook_id drifted: {quiz_request}")
    for index, item in enumerate(quiz_items):
        if not isinstance(item, dict):
            raise SmokeFailure(f"compose frontend practice_generation quiz_items[{index}] is not an object: {quiz_items}")
        assert_ai_worker_quiz_item_metadata(item, "data-structure", f"quiz_items[{index}]")
    wait_for_ai_worker_latest_quiz(
        client,
        user_id=user_id,
        subject_id="data-structure",
        timeout_seconds=8.0,
    )


def poll_chat_job_until_completed(
        client: FrontendApiClient,
        job_id: str,
        *,
        timeout_seconds: float,
) -> dict[str, object]:
    deadline = time.monotonic() + max(1.0, timeout_seconds)
    last_response: object = None
    while time.monotonic() < deadline:
        response = client.request_operation("pollChatJob", params={"job_id": job_id})
        if not isinstance(response, dict):
            raise SmokeFailure(f"compose frontend pollChatJob returned a non-object response: {response}")
        if "retry_after_ms" not in response:
            raise SmokeFailure(f"compose frontend completed pollChatJob did not expose retry_after_ms: {response}")
        status = response.get("status")
        if status == "completed":
            return response
        if status == "failed":
            raise SmokeFailure(f"compose frontend chat-routed practice_generation failed before completion: {response}")
        if status != "pending":
            raise SmokeFailure(f"compose frontend completed pollChatJob returned unexpected status: {response}")
        last_response = response
        retry_after_ms = int(response.get("retry_after_ms") or 500)
        time.sleep(min(max(retry_after_ms / 1000.0, 0.1), 1.0))
    raise SmokeFailure(
        f"compose frontend chat-routed practice_generation did not complete within {timeout_seconds:.1f}s: "
        f"{last_response}"
    )


def wait_for_ai_worker_latest_quiz(
        client: FrontendApiClient,
        *,
        user_id: str,
        subject_id: str,
        timeout_seconds: float,
) -> None:
    deadline = time.monotonic() + max(1.0, timeout_seconds)
    last_latest: object = None
    while time.monotonic() < deadline:
        latest = client.request_operation("latestQuiz", params={"user_id": user_id}, query={"subject_id": subject_id})
        latest_items = field(latest, "quiz_items", "quizItems")
        last_latest = latest
        if isinstance(latest_items, list):
            for item in latest_items:
                if isinstance(item, dict) and field(item, "source_type", "sourceType") == "ai_worker":
                    if field(latest, "subject_id", "subjectId", "notebookId") != subject_id:
                        raise SmokeFailure(f"compose frontend AI-worker latestQuiz notebook drifted: {latest}")
                    assert_ai_worker_quiz_item_metadata(item, subject_id, "latestQuiz.ai_worker_item")
                    return
        time.sleep(0.5)
    raise SmokeFailure(f"compose frontend latestQuiz did not persist chat-generated AI worker pack: {last_latest}")


def assert_ai_worker_quiz_item_metadata(item: dict[str, object], subject_id: str, label: str) -> None:
    if field(item, "subject_id", "subjectId") != subject_id:
        raise SmokeFailure(f"compose frontend {label} subject_id drifted: {item}")
    if field(item, "notebook_id", "notebookId") != subject_id:
        raise SmokeFailure(f"compose frontend {label} notebook_id drifted: {item}")
    if field(item, "source_type", "sourceType") != "ai_worker":
        raise SmokeFailure(f"compose frontend {label} source_type did not come from AI worker: {item}")
    if field(item, "source_name", "sourceName") != "QuestionGenerationGraph":
        raise SmokeFailure(f"compose frontend {label} source_name did not preserve QuestionGenerationGraph: {item}")


def poll_chat_job_until_failed(
        client: FrontendApiClient,
        job_id: str,
        *,
        timeout_seconds: float,
) -> dict[str, object]:
    deadline = time.monotonic() + max(1.0, timeout_seconds)
    last_response: object = None
    while time.monotonic() < deadline:
        response = client.request_operation("pollChatJob", params={"job_id": job_id})
        if not isinstance(response, dict):
            raise SmokeFailure(f"compose frontend pollChatJob returned a non-object response: {response}")
        if "retry_after_ms" not in response:
            raise SmokeFailure(f"compose frontend pollChatJob did not expose retry_after_ms: {response}")
        status = response.get("status")
        if status == "failed":
            return response
        if status == "completed":
            raise SmokeFailure(f"compose frontend forced pending chat completed unexpectedly: {response}")
        if status != "pending":
            raise SmokeFailure(f"compose frontend pollChatJob returned unexpected status: {response}")
        last_response = response
        retry_after_ms = int(response.get("retry_after_ms") or 500)
        time.sleep(min(max(retry_after_ms / 1000.0, 0.1), 1.0))
    raise SmokeFailure(f"compose frontend forced pending chat did not fail within {timeout_seconds:.1f}s: {last_response}")


def pause_ai_request_routing(channel_name: str, queue_env_var: str, *, timeout: float) -> None:
    update_ai_request_binding(channel_name, queue_env_var, bind=False, timeout=timeout)


def resume_ai_request_routing(channel_name: str, queue_env_var: str, *, timeout: float) -> None:
    update_ai_request_binding(channel_name, queue_env_var, bind=True, timeout=timeout)


def update_ai_request_binding(channel_name: str, queue_env_var: str, *, bind: bool, timeout: float) -> None:
    exchange = quote(ai_task_exchange(channel_name), safe="")
    routing_key = ai_task_routing_key(channel_name)
    queue_name = os.getenv(queue_env_var) or f"ai.{routing_key}"
    queue = quote(queue_name, safe="")
    routing = quote(routing_key, safe="")
    if bind:
        rabbit_request(
            "POST",
            f"/bindings/%2F/e/{exchange}/q/{queue}",
            {"routing_key": routing_key, "arguments": {}},
            timeout=timeout,
        )
        return
    try:
        rabbit_request("DELETE", f"/bindings/%2F/e/{exchange}/q/{queue}/{routing}", timeout=timeout)
    except SmokeFailure as exc:
        if "with 404" not in str(exc):
            raise


def publish_forced_failed_ai_result(job_id: str, request_id: str, *, timeout: float) -> None:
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
            "code": "smoke_forced_compose_frontend_failure",
            "error": "Compose H5 smoke forced this pending chat job to fail.",
            "reason": "smoke_forced_compose_frontend_failure",
            "retryable": False,
            "request_id": request_id,
            "job_id": job_id,
        },
        "metrics": {
            "source": "compose_frontend_java_gateway_cutover_smoke",
            "request_id": request_id,
        },
    }
    published = rabbit_request(
        "POST",
        f"/exchanges/%2F/{quote(ai_task_exchange('qaResult'), safe='')}/publish",
        {
            "properties": {"content_type": "application/json"},
            "routing_key": ai_task_routing_key("qaResult"),
            "payload": json.dumps(result, ensure_ascii=False),
            "payload_encoding": "string",
        },
        timeout=timeout,
    )
    if not isinstance(published, dict) or published.get("routed") is not True:
        raise SmokeFailure(f"compose frontend forced qa.result did not route through RabbitMQ: {published}")


def rabbit_request(
        method: str,
        path: str,
        payload: dict[str, object] | None = None,
        *,
        timeout: float,
) -> object:
    base_url = os.getenv("RABBITMQ_MANAGEMENT_BASE", DEFAULT_RABBITMQ_MANAGEMENT_BASE).rstrip("/")
    username = os.getenv("RABBITMQ_USER", DEFAULT_RABBITMQ_USER)
    password = os.getenv("RABBITMQ_PASSWORD", DEFAULT_RABBITMQ_PASSWORD)
    headers = {
        "Accept": "application/json",
        "Authorization": "Basic " + b64encode(f"{username}:{password}".encode("utf-8")).decode("ascii"),
    }
    data = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    url = f"{base_url}{path}"
    request = Request(url, method=method, data=data, headers=headers)
    try:
        with urlopen(request, timeout=timeout) as response:
            body = response.read().decode("utf-8", errors="replace")
            return parse_json_payload(method, url, body)
    except HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        raise SmokeFailure(f"{method} {url} failed with {exc.code}: {body[:300]}") from exc
    except URLError as exc:
        raise SmokeFailure(f"{method} {url} failed: {exc}") from exc


def find_mastery_item(mastery: object, knowledge_point: str) -> dict[str, object] | None:
    items = mastery.get("items") if isinstance(mastery, dict) else None
    if not isinstance(items, list):
        return None
    for item in items:
        if isinstance(item, dict) and field(item, "knowledge_point", "knowledgePoint") == knowledge_point:
            return item
    return None


def learning_center_has_concept(learning_center: object, subject_id: str, concept_name: str) -> bool:
    if not isinstance(learning_center, dict):
        return False
    for subject in learning_center.get("subjects") or []:
        if not isinstance(subject, dict) or field(subject, "subject_id", "subjectId", "id") != subject_id:
            continue
        for concept in learning_center_concepts(subject):
            if (
                    isinstance(concept, dict)
                    and field(
                        concept,
                        "name",
                        "concept_name",
                        "conceptName",
                        "knowledge_point",
                        "knowledgePoint",
                    ) == concept_name
            ):
                return True
    return False


def learning_center_concepts(node: object) -> list[dict[str, object]]:
    if not isinstance(node, dict):
        return []
    concepts: list[dict[str, object]] = []
    direct = node.get("concepts")
    if isinstance(direct, list):
        concepts.extend(concept for concept in direct if isinstance(concept, dict))
    for child_key in ("chapters", "topics"):
        children = node.get(child_key)
        if isinstance(children, list):
            for child in children:
                concepts.extend(learning_center_concepts(child))
    return concepts


def field(mapping: object, *keys: str) -> object:
    if not isinstance(mapping, dict):
        return None
    for key in keys:
        if key in mapping:
            return mapping[key]
    return None


def camel_alias(snake_name: str) -> str:
    parts = snake_name.split("_")
    return parts[0] + "".join(part[:1].upper() + part[1:] for part in parts[1:])


def assert_session_read_model(
        client: FrontendApiClient,
        *,
        user_id: str,
        expected_session_ids: list[str],
        absent_session_ids: list[str],
) -> None:
    sessions = client.request_operation("listSessions", params={"user_id": user_id})
    if not isinstance(sessions, list):
        raise SmokeFailure(f"compose frontend listSessions did not return a list: {sessions}")
    session_ids = {
        str(session.get("id") or "")
        for session in sessions
        if isinstance(session, dict)
    }
    missing = [session_id for session_id in expected_session_ids if session_id not in session_ids]
    if missing:
        raise SmokeFailure(f"compose frontend listSessions missed session(s) {missing}: {sessions}")
    unexpected = [session_id for session_id in absent_session_ids if session_id in session_ids]
    if unexpected:
        raise SmokeFailure(f"compose frontend listSessions kept unexpected replay/deleted session(s) {unexpected}: {sessions}")


def request_chat_sync(
        client: FrontendApiClient,
        *,
        user_id: str,
        session_id: str,
        expected_session_id: str | None = None,
        client_request_id: str,
        question: str,
) -> dict[str, object]:
    payload = client.request_operation(
        "chatSync",
        body={
            "user_id": user_id,
            "session_id": session_id,
            "subject_id": "data-structure",
            "question": question,
            "allow_web": False,
            "client_request_id": client_request_id,
        },
    )
    if not isinstance(payload, dict):
        raise SmokeFailure(f"compose frontend /api/chat/sync returned a non-object response: {payload}")
    if payload.get("status") != "completed":
        raise SmokeFailure(f"compose frontend /api/chat/sync did not complete inline: {payload}")
    if payload.get("final_answer") != "2":
        raise SmokeFailure(f"compose frontend /api/chat/sync simple fact did not return final_answer=2: {payload}")
    expected = expected_session_id or session_id
    if payload.get("session_id") != expected:
        raise SmokeFailure(
            "compose frontend /api/chat/sync duplicate client_request_id did not reuse the original durable session: "
            f"expected={expected} payload={payload}"
        )
    if payload.get("job_id") not in (None, ""):
        raise SmokeFailure(f"compose frontend /api/chat/sync simple fact must not expose a polling job: {payload}")
    return payload


def request_chat_sse(
        client: FrontendApiClient,
        *,
        user_id: str,
        session_id: str,
        client_request_id: str,
        question: str,
) -> str:
    sse_status, sse_body, sse_headers = client.request_operation_text(
        "streamChat",
        body={
            "user_id": user_id,
            "session_id": session_id,
            "subject_id": "data-structure",
            "question": question,
            "allow_web": False,
            "client_request_id": client_request_id,
        },
        accept="text/event-stream",
    )
    if sse_status != 200:
        raise SmokeFailure(f"compose frontend /api/chat SSE returned {sse_status}: {sse_body[:300]}")
    content_type = str(sse_headers.get("content-type") or sse_headers.get("Content-Type") or "")
    if "text/event-stream" not in content_type.lower():
        raise SmokeFailure(
            f"compose frontend /api/chat did not preserve SSE content type: "
            f"content-type={content_type!r} body={sse_body[:300]}"
        )
    assert_sse_events(
        sse_body,
        ["status", "routing", "retrieval", "answer_delta", "explanation", "quiz", "memory", "done"],
    )
    if '"final_answer":"2"' not in sse_body and "final_answer:2" not in sse_body:
        raise SmokeFailure(f"compose frontend /api/chat SSE simple fact did not return final_answer=2: {sse_body}")
    return sse_body


def assert_sse_events(body: str, expected_events: list[str]) -> None:
    missing = [event for event in expected_events if f"event:{event}" not in body]
    if missing:
        raise SmokeFailure(f"compose frontend /api/chat SSE missing events {missing}: {body}")


def main() -> int:
    base_url = os.getenv("JAVA_COMPOSE_FRONTEND_BASE_URL", DEFAULT_FRONTEND_BASE_URL).rstrip("/")
    startup_timeout = float(os.getenv("FRONTEND_SMOKE_STARTUP_TIMEOUT_SECONDS", "60"))
    request_timeout = float(os.getenv("FRONTEND_SMOKE_REQUEST_TIMEOUT_SECONDS", "5"))
    wait_for_frontend(base_url, timeout_seconds=startup_timeout, request_timeout=request_timeout)
    assert_java_gateway_rewrite(base_url, request_timeout=request_timeout)
    assert_bearer_auth_proxy(base_url, request_timeout=request_timeout)
    assert_auth_refresh_login_logout_proxy(base_url, request_timeout=request_timeout)
    assert_authenticated_frontend_proxy(base_url, request_timeout=request_timeout)
    print(f"java compose frontend smoke ok base_url={base_url}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except SmokeFailure as exc:
        print(f"java compose frontend smoke failed: {exc}", file=sys.stderr)
        raise SystemExit(1) from exc
