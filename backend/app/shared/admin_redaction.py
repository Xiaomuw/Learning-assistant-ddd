from __future__ import annotations

import re
from typing import Any
from urllib.parse import urlparse


SENSITIVE_ADMIN_KEY_PHRASES = (
    "api_key",
    "apikey",
    "connection_string",
    "database_url",
    "db_url",
    "private_key",
    "reasoning_content",
    "tool_input",
)

SENSITIVE_ADMIN_KEY_TOKENS = (
    "answer",
    "answers",
    "authorization",
    "cookie",
    "credential",
    "credentials",
    "dsn",
    "input",
    "inputs",
    "key",
    "keys",
    "message",
    "messages",
    "output",
    "outputs",
    "password",
    "passwords",
    "prompt",
    "prompts",
    "question",
    "questions",
    "secret",
    "secrets",
    "token",
    "tokens",
)

SENSITIVE_ADMIN_ERROR_MARKERS = (
    "api_key",
    "apikey",
    "authorization",
    "bearer ",
    "password",
    "secret",
    "token",
)

SENSITIVE_ADMIN_VALUE_PATTERNS = (
    re.compile(r"\bsk-(?:proj-)?[A-Za-z0-9_-]{12,}\b"),
    re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b"),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9_]{20,}\b"),
    re.compile(r"\bxox[baprs]-[A-Za-z0-9-]{12,}\b"),
    re.compile(r"\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"),
    re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b"),
    re.compile(r"\bsk_(?:live|test)_[A-Za-z0-9]{16,}\b"),
    re.compile(r"\b[a-z][a-z0-9+.-]*://[^/\s:@]+:[^@\s]+@", re.IGNORECASE),
    re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----", re.IGNORECASE),
    re.compile(r"\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b"),
)

SAFE_ADMIN_LABEL_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
SAFE_ADMIN_IDENTIFIER_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,160}$")
SAFE_ADMIN_MODEL_ID_SEGMENT_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,80}$")
SAFE_ADMIN_HOST_RE = re.compile(r"^[A-Za-z0-9.-]{1,253}$")


def admin_key_is_sensitive(key: object) -> bool:
    camel_split = re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", str(key or ""))
    normalized = re.sub(r"[^a-zA-Z0-9]+", "_", camel_split).strip("_").lower()
    tokens = [part for part in normalized.split("_") if part]
    compact = "".join(tokens)
    return (
        any(phrase in normalized or phrase in compact for phrase in SENSITIVE_ADMIN_KEY_PHRASES)
        or any(token in SENSITIVE_ADMIN_KEY_TOKENS for token in tokens)
    )


def admin_value_is_sensitive(value: object) -> bool:
    text = str(value or "").strip()
    if not text:
        return False
    lowered = text.lower()
    return (
        admin_key_is_sensitive(text)
        or any(marker in lowered for marker in SENSITIVE_ADMIN_ERROR_MARKERS)
        or any(pattern.search(text) for pattern in SENSITIVE_ADMIN_VALUE_PATTERNS)
    )


def redact_admin_payload(value: Any) -> Any:
    if isinstance(value, dict):
        redacted: dict[str, Any] = {}
        for key, item in value.items():
            if admin_value_is_sensitive(key):
                redacted["[redacted_key]"] = "[redacted]"
            else:
                redacted[str(key)] = redact_admin_payload(item)
        return redacted
    if isinstance(value, list):
        return [redact_admin_payload(item) for item in value]
    if isinstance(value, str):
        return safe_admin_text(value)
    return value


def safe_admin_payload_keys(payload: Any) -> list[str]:
    if not isinstance(payload, dict):
        return []
    keys: list[str] = []
    for key in sorted((payload or {}).keys()):
        safe_key = "[redacted_key]" if admin_value_is_sensitive(key) else str(key)
        if safe_key not in keys:
            keys.append(safe_key)
    return keys


def safe_admin_label(value: Any, *, empty: str = "unknown", unsafe: str = "other") -> str:
    text = str(value or "").strip()
    if not text:
        return empty
    if admin_value_is_sensitive(text):
        return unsafe
    if not SAFE_ADMIN_LABEL_RE.fullmatch(text):
        return unsafe
    return text


def safe_admin_identifier(value: Any, *, empty: str = "", unsafe: str = "other") -> str:
    text = str(value or "").strip()
    if not text:
        return empty
    if admin_value_is_sensitive(text):
        return unsafe
    if not SAFE_ADMIN_IDENTIFIER_RE.fullmatch(text):
        return unsafe
    return text


def safe_admin_model_id(value: Any, *, empty: str = "", unsafe: str = "other") -> str:
    text = str(value or "").strip()
    if not text:
        return empty
    if len(text) > 160 or admin_value_is_sensitive(text):
        return unsafe
    segments = text.split("/")
    if any(segment in {"", ".", ".."} for segment in segments):
        return unsafe
    if not all(SAFE_ADMIN_MODEL_ID_SEGMENT_RE.fullmatch(segment) for segment in segments):
        return unsafe
    return text


def safe_admin_endpoint(value: Any, *, empty: str = "", unsafe: str = "other") -> str:
    text = str(value or "").strip()
    if not text:
        return empty
    if admin_value_is_sensitive(text):
        return unsafe
    parsed = urlparse(text if "://" in text else f"//{text}")
    if parsed.scheme and parsed.scheme not in {"http", "https"}:
        return unsafe
    if parsed.username or parsed.password:
        return unsafe
    host = parsed.hostname or ""
    if not host or admin_key_is_sensitive(host) or not SAFE_ADMIN_HOST_RE.fullmatch(host):
        return unsafe
    try:
        port = parsed.port
    except ValueError:
        return unsafe
    if port is not None and not (1 <= port <= 65535):
        return unsafe
    prefix = f"{parsed.scheme}://" if parsed.scheme else ""
    suffix = f":{port}" if port is not None else ""
    return f"{prefix}{host}{suffix}"


def safe_admin_text(value: Any, *, empty: str = "", unsafe: str = "[redacted]", max_chars: int = 160) -> str:
    text = str(value or "").strip()
    if not text:
        return empty
    if admin_value_is_sensitive(text):
        return unsafe
    if len(text) > max_chars:
        return f"{text[:max_chars]}..."
    return text


def redact_admin_error_message(value: str | None) -> str:
    text = str(value or "").strip()
    if not text:
        return ""
    return "[redacted]"
