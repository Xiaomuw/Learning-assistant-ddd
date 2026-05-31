from __future__ import annotations

from dataclasses import dataclass
import os
from typing import Any

from app.application.errors import ServiceUnavailableError, ValidationError
from app.infrastructure.db.repositories.settings import (
    set_app_setting_record,
)
from app.infrastructure.llm.provider import (
    build_model_option,
    list_selectable_chat_models,
    validate_chat_model_access,
)
from app.infrastructure.llm.config import (
    get_embedding_model,
    get_known_model_api_keys,
    get_locked_chat_model,
    get_model_switching_status,
    is_model_switching_enabled,
)
from app.infrastructure.llm.langsmith import get_langsmith_health_status
from app.infrastructure.llm.profile import get_model_profile
from app.services.runtime_models import ensure_available_active_chat_model, resolve_active_chat_model
from app.shared.schemas.contracts import ModelConfigSnapshot, ModelOptionRecord


@dataclass(frozen=True)
class ModelHealthSnapshot:
    chat_model: str
    chat_model_ok: bool
    chat_model_error: str | None = None
    model_switching_enabled: bool = False
    model_switching_status: str = "development"
    supports_tool_calling: bool = True
    supports_structured_output: bool = True


def _locked_model_config_snapshot() -> ModelConfigSnapshot:
    locked_model = get_locked_chat_model()
    option = build_model_option(locked_model) or {
        "id": locked_model,
        "label": locked_model,
        "provider": "OpenAI",
        "family": "GPT",
    }
    return ModelConfigSnapshot(
        current_model=locked_model,
        embedding_model=get_embedding_model(),
        available_models=[ModelOptionRecord.model_validate(option)],
        model_switching_enabled=False,
        model_switching_status=get_model_switching_status(),
        locked_model=locked_model,
    )


def build_model_config_response(*, force_refresh: bool = False) -> ModelConfigSnapshot:
    if not is_model_switching_enabled():
        return _locked_model_config_snapshot()

    current_model = ensure_available_active_chat_model(force_refresh=force_refresh)
    available_models = list_selectable_chat_models(force_refresh=force_refresh)

    if current_model not in {item["id"] for item in available_models}:
        current_option = build_model_option(current_model)
        if current_option:
            available_models = [current_option, *available_models]

    if not available_models:
        raise ServiceUnavailableError("当前账号未获取到可用聊天模型")

    return ModelConfigSnapshot(
        current_model=current_model,
        embedding_model=get_embedding_model(),
        available_models=[ModelOptionRecord.model_validate(item) for item in available_models],
        model_switching_enabled=True,
        model_switching_status=get_model_switching_status(),
        locked_model=get_locked_chat_model(),
    )


def update_active_chat_model(chat_model: str) -> ModelConfigSnapshot:
    locked_model = get_locked_chat_model()
    if not is_model_switching_enabled():
        if chat_model != locked_model:
            option = build_model_option(locked_model) or {}
            label = str(option.get("label") or locked_model)
            raise ValidationError(f"当前部署未启用模型切换，当前仅支持 {label}")
        set_app_setting_record("chat_model", locked_model)
        return _locked_model_config_snapshot()

    available_models = list_selectable_chat_models(force_refresh=True)
    if not available_models:
        raise ServiceUnavailableError("当前账号未获取到可用聊天模型")

    available_ids = {item["id"] for item in available_models}
    if chat_model not in available_ids:
        raise ValidationError("该模型当前不可选，系统只展示当前账号真实可用的聊天模型")

    is_valid, error_message = validate_chat_model_access(chat_model)
    if not is_valid:
        raise ValidationError(f"该模型当前账号不可用或响应不稳定：{error_message}")

    set_app_setting_record("chat_model", chat_model)
    return build_model_config_response(force_refresh=True)


def get_model_health_snapshot(chat_model: str | None = None) -> ModelHealthSnapshot:
    selected_model = (
        chat_model
        if chat_model and is_model_switching_enabled()
        else resolve_active_chat_model(get_locked_chat_model())
    )
    profile = get_model_profile(selected_model)
    ok, error_message = validate_chat_model_access(selected_model)
    return ModelHealthSnapshot(
        chat_model=selected_model,
        chat_model_ok=ok,
        chat_model_error=error_message,
        model_switching_enabled=is_model_switching_enabled(),
        model_switching_status=get_model_switching_status(),
        supports_tool_calling=profile.supports_tool_calling,
        supports_structured_output=profile.supports_structured_output,
    )


def get_langsmith_health_snapshot() -> dict[str, Any]:
    return get_langsmith_health_status()


def redact_model_health_error(error_message: str | None) -> str | None:
    if not error_message:
        return None
    redacted = str(error_message)
    for access_key in get_known_model_api_keys():
        redacted = redacted.replace(access_key, "[redacted]")
    return redacted
