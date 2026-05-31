from __future__ import annotations

import os
import re
import time
from typing import Any

from .backend_bridge import ensure_backend_on_path
from .contracts import AiTaskCommand, AiTaskResult, AiTaskResultStatus, AiTaskType, SourcePolicy
from .generated_contracts import (
    CHAT_RESPONSE_QUESTION_TYPES,
    CHAT_RESPONSE_ROUTES,
    LEARNING_EVENT_TYPES,
    PRACTICE_GENERATION_STATUSES,
    QUIZ_DIFFICULTIES,
    QUIZ_OPTION_KEYS,
    QUIZ_QUESTION_TYPES,
    QUIZ_REQUEST_ACTIONS,
    QUIZ_REQUEST_INTENTS,
    QUIZ_REQUEST_SOURCES,
    QUIZ_TARGET_MODULES,
)


MAX_ANSWER_REPAIR_ATTEMPTS = 1
ANSWER_REPAIR_ATTEMPTS_ENV = "AI_WORKER_MAX_ANSWER_REPAIR_ATTEMPTS"
EVIDENCE_OBJECT_KEYS = ("evidence", "answer_evidence", "evidence_chunks")
EXTERNAL_EVIDENCE_SOURCE_TYPES = {"web", "external", "internet", "search_result"}
EXTERNAL_EVIDENCE_REF_PREFIXES = ("web:", "web://", "external:", "external://", "http://", "https://")
LEGACY_EXTERNAL_EVIDENCE_REF_PREFIXES = ("web-", "external-")
PRACTICE_GENERATION_CONTRACT_VIOLATION = "practice_generation_contract_violation"
QUIZ_REQUEST_SOURCE_ALIASES = {
    "current_context": QUIZ_REQUEST_SOURCES["CURRENT_QUESTION"],
    "default": QUIZ_REQUEST_SOURCES["UNKNOWN"],
}
MASTERY_OUTPUT_EVENT_TYPES = {
    LEARNING_EVENT_TYPES["MASTERY_UPDATED"],
    LEARNING_EVENT_TYPES["NEXT_STEP_RECOMMENDED"],
}
MASTERY_INPUT_EVENT_TYPES = {
    LEARNING_EVENT_TYPES["PRACTICE_ATTEMPT_SUBMITTED"],
    LEARNING_EVENT_TYPES["ATTEMPT_SCORED"],
    LEARNING_EVENT_TYPES["QUESTION_ANSWERED"],
    LEARNING_EVENT_TYPES["CONCEPT_EXPLAINED"],
    LEARNING_EVENT_TYPES["EVIDENCE_USED"],
    LEARNING_EVENT_TYPES["TOOL_FALLBACK_USED"],
    LEARNING_EVENT_TYPES["INSUFFICIENT_EVIDENCE"],
    LEARNING_EVENT_TYPES["ANSWER_REPAIRED"],
    LEARNING_EVENT_TYPES["MISCONCEPTION_DETECTED"],
    LEARNING_EVENT_TYPES["HINT_REQUESTED"],
    LEARNING_EVENT_TYPES["STUCK_REPORTED"],
}
MASTERY_INPUT_EVENT_TYPE_ALIASES = {
    "practice_attempt": LEARNING_EVENT_TYPES["PRACTICE_ATTEMPT_SUBMITTED"],
    "practice_attempted": LEARNING_EVENT_TYPES["PRACTICE_ATTEMPT_SUBMITTED"],
    "qa_answered": LEARNING_EVENT_TYPES["QUESTION_ANSWERED"],
    "qa_exposure": LEARNING_EVENT_TYPES["EVIDENCE_USED"],
}


def dispatch_task(command: AiTaskCommand) -> AiTaskResult:
    started = time.perf_counter()
    try:
        if command.task_type == AiTaskType.QA:
            result = _run_existing_python_qa(command)
        elif command.task_type == AiTaskType.PRACTICE_GENERATION:
            result = _run_existing_practice_generation(command)
        elif command.task_type == AiTaskType.MASTERY_EVALUATION:
            result = _run_existing_mastery_evaluation(command)
        else:
            result = AiTaskResult.failed(command, "unsupported_task_type", f"Unsupported task_type: {command.task_type}")
    except Exception as exc:  # noqa: BLE001 - worker must return structured failure to Java
        result = AiTaskResult.failed(command, _safe_error_reason(exc), _safe_error_message(exc))

    result = _enforce_result_task_id(command, result)
    elapsed_ms = int((time.perf_counter() - started) * 1000)
    if result.status == AiTaskResultStatus.COMPLETED and elapsed_ms > command.deadline_ms:
        timeout_result = AiTaskResult.failed(
            command,
            "timeout",
            "Python AI Worker 任务超过 Java 发布的 deadline_ms；本轮结果已被拒绝。",
        )
        result = timeout_result.model_copy(
            update={
                "metrics": {
                    **result.metrics,
                    "request_id": command.request_id,
                    "latency_ms": elapsed_ms,
                    "deadline_ms": command.deadline_ms,
                    "policy_guard": "ai_task_deadline_exceeded",
                    "discarded_status": AiTaskResultStatus.COMPLETED.value,
                }
            }
        )

    metrics = dict(result.metrics)
    metrics.setdefault("latency_ms", elapsed_ms)
    metrics.setdefault("deadline_ms", command.deadline_ms)
    metrics.setdefault("request_id", command.request_id)
    return result.model_copy(update={"metrics": metrics})


def _enforce_result_task_id(command: AiTaskCommand, result: AiTaskResult) -> AiTaskResult:
    if result.task_id == command.task_id:
        return result
    failure = AiTaskResult.failed(
        command,
        "ai_task_result_task_id_mismatch",
        "Python AI Worker runtime returned a result for a different task_id; this result was discarded.",
    )
    error = dict(failure.error or {})
    error.update(
        {
            "expected_task_id": command.task_id,
            "actual_task_id": result.task_id,
        }
    )
    metrics = dict(result.metrics)
    metrics.update(
        {
            "request_id": command.request_id,
            "policy_guard": "ai_task_result_task_id_mismatch",
            "expected_task_id": command.task_id,
            "actual_task_id": result.task_id,
            "discarded_status": result.status.value,
        }
    )
    return failure.model_copy(update={"error": error, "metrics": metrics})


def _run_existing_python_qa(command: AiTaskCommand) -> AiTaskResult:
    """Bridge to the existing FastAPI/LangGraph runtime during the parallel rewrite."""
    effective_allow_web = _effective_allow_web(command)
    if (
        command.source_policy == SourcePolicy.NOTEBOOK_ONLY
        and _has_explicit_internal_evidence_input(command)
        and not _prefetched_evidence(command)
    ):
        return _notebook_insufficient_result(
            command,
            metrics={
                "request_id": command.request_id,
                "runtime": "prefetched_evidence_gate",
                "effective_allow_web": effective_allow_web,
                "source_policy": command.source_policy.value,
                "chat_model": command.chat_model or "",
            },
        )
    execution, final_state = _invoke_existing_chat_runtime(command, allow_web=effective_allow_web)
    result = _result_from_qa_execution(command, execution, final_state)
    return _enforce_worker_policy(command, result, final_state)


def _invoke_existing_chat_runtime(command: AiTaskCommand, *, allow_web: bool):
    _ensure_backend_on_path()
    from app.application.chat.service import run_chat_once_with_state  # type: ignore

    return run_chat_once_with_state(
        user_id=command.user_id,
        session_id=command.session_id,
        question=command.question,
        subject_id=command.notebook_id,
        thinking_mode=False,
        allow_web=allow_web,
        source_policy=command.source_policy.value,
        client_request_id=command.client_request_id,
        request_id=command.request_id,
        model_name=command.chat_model,
        prefetched_evidence=_prefetched_evidence(command),
        max_repair_count=_max_answer_repair_attempts(command),
        persist=False,
    )


def _result_from_qa_execution(command: AiTaskCommand, execution: Any, final_state: dict[str, Any]) -> AiTaskResult:
    final_response = {
        "question_type": execution.question_type,
        "route": execution.route,
        "final_answer": execution.final_answer,
        "answer": execution.final_answer,
        "explanation": execution.explanation.model_dump(mode="json"),
        "memory": execution.memory.model_dump(mode="json"),
        "web_search_attempted": _bool_value(final_state.get("web_search_attempted", False)),
        "web_search_used": _bool_value(final_state.get("web_search_used", False)),
        "web_search_error": str(final_state.get("web_search_error") or ""),
        "reasoning_summary": str(final_state.get("reasoning_summary") or ""),
        "source_usage": str(final_state.get("source_usage") or command.source_policy.value),
        "primary_model_id": str(final_state.get("model_name") or command.chat_model or ""),
    }
    return AiTaskResult(
        task_id=command.task_id,
        status=AiTaskResultStatus.COMPLETED,
        final_response=final_response,
        quiz_items=[item.model_dump(mode="json") for item in execution.quiz_items],
        learning_events=list(final_state.get("learning_events") or []),
        tool_invocation_trace=dict(final_state.get("tool_invocation_trace") or {}),
        evidence_refs=_evidence_refs(final_state),
        external_evidence_judgement=dict(final_state.get("external_evidence_judgement") or {}),
        metrics={
            "request_id": command.request_id,
            "runtime": "existing_python_qagraph",
            "chat_model": command.chat_model or "",
        },
    )


def _effective_allow_web(command: AiTaskCommand) -> bool:
    return bool(command.allow_web) and command.source_policy != SourcePolicy.NOTEBOOK_ONLY


def _command_subject_id(command: AiTaskCommand, *fallbacks: Any) -> str:
    payload = command.payload or {}
    return _first_text(command.notebook_id, payload.get("subject_id"), payload.get("notebook_id"), *fallbacks)


def _prefetched_evidence(command: AiTaskCommand) -> list[dict[str, Any]]:
    payload = command.payload or {}
    candidates = payload.get("internal_evidence")
    if not candidates and isinstance(payload.get("retrieval_context"), dict):
        candidates = payload["retrieval_context"].get("chunks")
    return _dict_list(candidates)


def _has_explicit_internal_evidence_input(command: AiTaskCommand) -> bool:
    payload = command.payload or {}
    if "internal_evidence" in payload:
        return True
    retrieval_context = payload.get("retrieval_context")
    return isinstance(retrieval_context, dict) and "chunks" in retrieval_context


def _enforce_worker_policy(
    command: AiTaskCommand,
    result: AiTaskResult,
    final_state: dict[str, Any],
) -> AiTaskResult:
    metrics = dict(result.metrics)
    metrics["effective_allow_web"] = _effective_allow_web(command)
    metrics["source_policy"] = command.source_policy.value
    metrics["chat_model"] = command.chat_model or ""
    answer_repair_attempt_count = _answer_repair_attempt_count(final_state, result)
    max_answer_repair_attempts = _max_answer_repair_attempts(command)
    metrics["answer_repair_attempt_count"] = answer_repair_attempt_count
    metrics["max_answer_repair_attempts"] = max_answer_repair_attempts
    if command.source_policy == SourcePolicy.NOTEBOOK_ONLY and _did_use_web(final_state, result):
        return AiTaskResult.failed(
            command,
            "source_policy_violation",
            "notebook_only 请求禁止联网搜索；本轮结果已被 AI Worker 拒绝。",
        ).model_copy(update={"metrics": metrics})
    if answer_repair_attempt_count > max_answer_repair_attempts:
        return AiTaskResult.failed(
            command,
            "answer_repair_retry_limit_exceeded",
            "answer_repair 已超过 AI Worker 允许的最大修复次数；本轮结果已被拒绝。",
        ).model_copy(update={"metrics": {**metrics, "policy_guard": "answer_repair_retry_cap"}})
    if command.source_policy == SourcePolicy.NOTEBOOK_ONLY and _notebook_only_lacks_evidence(final_state, result):
        return _notebook_insufficient_result(command, metrics=metrics)
    if _has_unjudged_external_answer_evidence(final_state, result):
        return AiTaskResult.failed(
            command,
            "external_evidence_policy_violation",
            "联网证据必须先通过 external evidence judge，才能合并进最终回答证据。",
        ).model_copy(update={"metrics": {**metrics, "policy_guard": "external_evidence_requires_judge"}})
    return result.model_copy(update={"metrics": metrics})


def _did_use_web(final_state: dict[str, Any], result: AiTaskResult) -> bool:
    if _bool_value(final_state.get("web_search_used")) or _bool_value(final_state.get("web_search_attempted")):
        return True
    trace = result.tool_invocation_trace or {}
    if _bool_value(trace.get("didUseWebSearch")):
        return True
    for call in [*list(trace.get("toolCalls") or []), *list(trace.get("tool_calls") or [])]:
        if _tool_call_uses_web_search(call):
            return True
    if _external_evidence_refs(result):
        return True
    for item in _evidence_objects(final_state, result.final_response):
        if _is_external_evidence_object(item):
            return True
    return False


def _tool_call_uses_web_search(call: Any) -> bool:
    if not isinstance(call, dict):
        return False
    provider = str(call.get("provider") or "").strip().lower()
    haystack = " ".join(
        str(call.get(key) or "").strip().lower()
        for key in ("name", "tool", "capability", "provider", "type")
    )
    web_search_markers = (
        "web_search",
        "web search",
        "search_web",
        "internet_search",
        "internet search",
        "browser_search",
        "browser search",
        "tavily",
        "serpapi",
    )
    if any(marker in haystack for marker in web_search_markers):
        return True
    return provider in {"web", "internet", "browser"} and "search" in haystack


def _notebook_only_lacks_evidence(final_state: dict[str, Any], result: AiTaskResult) -> bool:
    if result.evidence_refs:
        return False
    gate = final_state.get("evidence_gate") if isinstance(final_state.get("evidence_gate"), dict) else {}
    if gate.get("insufficient"):
        return False
    final_response = result.final_response or {}
    answer_mode = str(_nested_value(final_response, "ui_payload", "answer_mode") or "").lower()
    if "insufficient" in answer_mode:
        return False
    answer = str(final_response.get("final_answer") or final_response.get("answer") or "")
    return bool(answer.strip())


def _has_unjudged_external_answer_evidence(final_state: dict[str, Any], result: AiTaskResult) -> bool:
    final_response = result.final_response or {}
    web_items = [item for item in _evidence_objects(final_state, final_response) if _is_external_evidence_object(item)]
    declares_external_answer_source = _declares_external_answer_source(final_state, final_response)
    external_refs = _external_evidence_refs(
        result,
        include_legacy_external_refs=declares_external_answer_source,
    )
    if declares_external_answer_source:
        if not web_items and not external_refs:
            external_refs.add("__external_answer_without_refs__")
    if not web_items and not external_refs:
        return False
    judgement = _dict_or_empty(final_state.get("external_evidence_judgement"))
    if not judgement:
        judgement = _dict_or_empty(result.external_evidence_judgement)
    gate = _dict_or_empty(final_state.get("external_evidence_gate"))
    status = str(judgement.get("status") or "").lower()
    accepted = (
        _bool_value(gate.get("sufficient"))
        or _bool_value(judgement.get("sufficient"))
        or _bool_value(judgement.get("accepted"))
        or status in {"strong", "partial", "sufficient", "accepted"}
    )
    if not accepted:
        return True
    usable_refs = _string_set(
        gate.get("usable_evidence_refs"),
        judgement.get("usable_evidence_refs"),
        judgement.get("evidence_refs"),
    )
    if not usable_refs:
        return False
    web_ids = {_evidence_ref(item) for item in web_items if _evidence_ref(item)}
    web_ids.update(external_refs)
    return bool(web_ids) and not web_ids.issubset(usable_refs)


def _declares_external_answer_source(final_state: dict[str, Any], final_response: dict[str, Any]) -> bool:
    source_usage = str(final_response.get("source_usage") or final_state.get("source_usage") or "").strip().lower()
    if source_usage in {"web", "mixed", "external"}:
        return True
    if _bool_value(final_response.get("web_search_used")) or _bool_value(final_state.get("web_search_used")):
        return True
    return bool(_dict_list(final_response.get("external_tool_calls")))


def _evidence_objects(*sources: Any) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    for source in sources:
        if not isinstance(source, dict):
            continue
        for key in EVIDENCE_OBJECT_KEYS:
            items.extend(_dict_list(source.get(key)))
        nested_final_response = source.get("final_response")
        if isinstance(nested_final_response, dict):
            for key in EVIDENCE_OBJECT_KEYS:
                items.extend(_dict_list(nested_final_response.get(key)))
    return items


def _is_external_evidence_object(item: dict[str, Any]) -> bool:
    source_type = str(item.get("source_type") or item.get("sourceType") or "").strip().lower()
    if source_type in EXTERNAL_EVIDENCE_SOURCE_TYPES:
        return True
    if source_type:
        return False
    source_id = str(item.get("source_id") or item.get("sourceId") or "").strip().lower()
    return source_id.startswith("http://") or source_id.startswith("https://")


def _evidence_ref(item: dict[str, Any]) -> str:
    return str(
        item.get("id")
        or item.get("evidence_id")
        or item.get("evidenceId")
        or item.get("source_id")
        or item.get("sourceId")
        or ""
    ).strip()


def _external_evidence_refs(result: AiTaskResult, *, include_legacy_external_refs: bool = False) -> set[str]:
    refs: set[str] = set()
    for value in list(result.evidence_refs or []):
        ref = str(value or "").strip()
        if _is_external_evidence_ref(ref, include_legacy_external_refs=include_legacy_external_refs):
            refs.add(ref)
    return refs


def _is_external_evidence_ref(ref: str, *, include_legacy_external_refs: bool = False) -> bool:
    normalized = ref.lower()
    if not normalized:
        return False
    if normalized.startswith(EXTERNAL_EVIDENCE_REF_PREFIXES):
        return True
    return include_legacy_external_refs and normalized.startswith(LEGACY_EXTERNAL_EVIDENCE_REF_PREFIXES)


def _max_answer_repair_attempts(command: AiTaskCommand) -> int:
    worker_cap = _bounded_nonnegative_int(
        os.getenv(ANSWER_REPAIR_ATTEMPTS_ENV),
        default=MAX_ANSWER_REPAIR_ATTEMPTS,
    )
    payload = command.payload or {}
    requested = _first_nonnegative_int(
        payload.get("max_answer_repair_attempts"),
        payload.get("max_repair_count"),
    )
    if requested is None:
        return worker_cap
    return min(requested, worker_cap)


def _answer_repair_attempt_count(final_state: dict[str, Any], result: AiTaskResult) -> int:
    candidates = [
        final_state.get("answer_repair_attempt_count"),
        final_state.get("repair_count"),
        _nested_value(final_state, "quality_check", "repair_attempt_count"),
        _nested_value(final_state, "answer_quality", "answer_repair_count"),
        _nested_value(final_state, "answer_quality", "repair_count"),
        _nested_value(final_state, "final_response", "ui_payload", "repair_attempt_count"),
        _nested_value(result.final_response or {}, "ui_payload", "repair_attempt_count"),
    ]
    return max(_bounded_nonnegative_int(value, default=0) for value in candidates)


def _bounded_nonnegative_int(value: Any, *, default: int) -> int:
    try:
        return max(0, int(value))
    except (TypeError, ValueError):
        return max(0, default)


def _first_nonnegative_int(*values: Any) -> int | None:
    for value in values:
        if value is None:
            continue
        try:
            return max(0, int(value))
        except (TypeError, ValueError):
            continue
    return None


def _notebook_insufficient_result(command: AiTaskCommand, *, metrics: dict[str, Any]) -> AiTaskResult:
    answer = "当前 notebook 资料不足，无法只依据 notebook 回答这个问题。请补充相关资料，或切换到允许外部资料的 source_policy。"
    metrics = dict(metrics)
    metrics.setdefault("answer_repair_attempt_count", 0)
    metrics.setdefault("max_answer_repair_attempts", _max_answer_repair_attempts(command))
    return AiTaskResult(
        task_id=command.task_id,
        status=AiTaskResultStatus.COMPLETED,
        final_response={
            "question_type": CHAT_RESPONSE_QUESTION_TYPES["CONCEPT"],
            "route": CHAT_RESPONSE_ROUTES["EXPLAIN"],
            "final_answer": answer,
            "answer": answer,
            "explanation": {
                "topic": "notebook 证据不足",
                "thinking": answer,
                "steps": ["source_policy=notebook_only 时只能使用 notebook evidence。", "当前结果缺少可引用的 notebook evidence。"],
                "mistakes": "",
                "similar": [],
            },
            "source_usage": SourcePolicy.NOTEBOOK_ONLY.value,
            "web_search_attempted": False,
            "web_search_used": False,
            "web_search_error": "",
            "ui_payload": {
                "answer_mode": "insufficient_notebook",
                "source_policy": SourcePolicy.NOTEBOOK_ONLY.value,
            },
        },
        learning_events=[
            {
                "event_type": LEARNING_EVENT_TYPES["INSUFFICIENT_EVIDENCE"],
                "user_id": command.user_id,
                "payload": {
                    "source_policy": SourcePolicy.NOTEBOOK_ONLY.value,
                    "question": command.question,
                    "request_id": command.request_id,
                },
            }
        ],
        tool_invocation_trace={
            "hasWebSearchTool": True,
            "webSearchEnabled": False,
            "toolCallCount": 0,
            "toolCalls": [],
            "didUseWebSearch": False,
            "didUseAnyTool": False,
            "sourcePolicy": SourcePolicy.NOTEBOOK_ONLY.value,
        },
        evidence_refs=[],
        external_evidence_judgement={},
        metrics={**metrics, "policy_guard": "notebook_only_insufficient_evidence"},
    )


def _nested_value(source: dict[str, Any], *keys: str) -> Any:
    current: Any = source
    for key in keys:
        if not isinstance(current, dict):
            return None
        current = current.get(key)
    return current


def _dict_or_empty(value: Any) -> dict[str, Any]:
    return dict(value) if isinstance(value, dict) else {}


def _string_set(*values: Any) -> set[str]:
    items: set[str] = set()
    for value in values:
        for item in list(value or []):
            text = str(item or "").strip()
            if text:
                items.add(text)
    return items


def _run_existing_practice_generation(command: AiTaskCommand) -> AiTaskResult:
    pack = _invoke_existing_practice_generation_runtime(command)
    raw_pack_items = list(getattr(pack, "items", []) or [])
    raw_items: list[dict[str, Any]] = []
    raw_quiz_request: dict[str, Any] = {}
    quiz_clarification: dict[str, Any] = {}
    raw_generation_status: dict[str, Any] = {}
    errors = [dict(item) for item in list(getattr(pack, "errors", []) or []) if isinstance(item, dict)]
    message = str(getattr(pack, "message", "") or "")
    try:
        raw_quiz_request = _dump_optional_practice_object(getattr(pack, "quiz_request", None), "quiz_request")
        quiz_clarification = _dump_optional_practice_object(
            getattr(pack, "quiz_clarification", None),
            "quiz_clarification",
        )
        raw_generation_status = _dump_optional_practice_object(
            getattr(pack, "generation_status", None),
            "generation_status",
        )
        raw_items = [
            _dump_practice_quiz_item(item, item_index)
            for item_index, item in enumerate(raw_pack_items)
        ]
        items = _normalize_practice_quiz_items(raw_items, command)
        quiz_request = _normalize_practice_quiz_request(command, raw_quiz_request, item_count=len(items))
        generation_status = _normalize_practice_generation_status(
            raw_generation_status,
            quiz_request=quiz_request,
            errors=errors,
            item_count=len(items),
        )
        _require_practice_generation_terminal_shape(items, generation_status)
    except ValueError as exc:
        return AiTaskResult.failed(command, PRACTICE_GENERATION_CONTRACT_VIOLATION, str(exc)).model_copy(
            update={
                "metrics": {
                    "request_id": command.request_id,
                    "runtime": "question_generation_graph",
                    "chat_model": command.chat_model or "",
                    "generated_count": len(raw_items),
                    "policy_guard": PRACTICE_GENERATION_CONTRACT_VIOLATION,
                }
            }
        )
    if generation_status.get("status") == PRACTICE_GENERATION_STATUSES["FAILED"]:
        return AiTaskResult.failed(
            command,
            "practice_generation_failed",
            _practice_generation_failure_message(message, errors),
        ).model_copy(
            update={
                "metrics": {
                    "request_id": command.request_id,
                    "runtime": "question_generation_graph",
                    "chat_model": command.chat_model or "",
                    "generated_count": len(items),
                    "generation_status": PRACTICE_GENERATION_STATUSES["FAILED"],
                }
            }
        )
    if not message:
        message = "已生成新的练习题。" if items else "已识别练习方向，但题目生成未返回可用题目。"
    return AiTaskResult(
        task_id=command.task_id,
        status=AiTaskResultStatus.COMPLETED,
        final_response={
            "question_type": CHAT_RESPONSE_QUESTION_TYPES["PRACTICE_GENERATION"],
            "route": CHAT_RESPONSE_ROUTES["PRACTICE"],
            "final_answer": message,
            "answer": message,
            "quiz_request": quiz_request,
            "quiz_clarification": quiz_clarification,
            "generation_status": generation_status,
            "errors": errors,
            "source_usage": command.source_policy.value,
            "primary_model_id": command.chat_model or "",
        },
        quiz_items=items,
        metrics={
            "request_id": command.request_id,
            "runtime": "question_generation_graph",
            "chat_model": command.chat_model or "",
            "generated_count": len(items),
        },
    )


def _dump_optional_practice_object(value: Any, field_name: str) -> dict[str, Any]:
    if value is None:
        return {}
    if isinstance(value, dict):
        dumped = dict(value)
    elif hasattr(value, "model_dump"):
        dumped = value.model_dump(mode="json")
    elif hasattr(value, "items"):
        dumped = dict(value)
    else:
        raise ValueError(f"{field_name} must be an object")
    if not isinstance(dumped, dict):
        raise ValueError(f"{field_name} must be an object")
    return dumped


def _dump_practice_quiz_item(value: Any, item_index: int) -> dict[str, Any]:
    if value is None:
        raise ValueError(f"quiz_items[{item_index}] must be an object")
    if isinstance(value, dict):
        dumped = dict(value)
    elif hasattr(value, "model_dump"):
        dumped = value.model_dump(mode="json")
    elif hasattr(value, "items"):
        dumped = dict(value)
    else:
        raise ValueError(f"quiz_items[{item_index}] must be an object")
    if not isinstance(dumped, dict):
        raise ValueError(f"quiz_items[{item_index}] must be an object")
    return dumped


def _normalize_practice_quiz_items(items: list[dict[str, Any]], command: AiTaskCommand) -> list[dict[str, Any]]:
    normalized: list[dict[str, Any]] = []
    for item_index, item in enumerate(items):
        if not isinstance(item, dict):
            raise ValueError(f"quiz_items[{item_index}] must be an object")
        if not item:
            raise ValueError(f"quiz_items[{item_index}] must be a non-empty object")
        copy = dict(item)
        question = str(copy.get("question") or "").strip()
        if not question:
            raise ValueError(f"quiz_items[{item_index}].question must be non-empty")
        copy["question"] = question
        copy["correct_option"] = _normalize_quiz_option_key(
            copy.get("correct_option", QUIZ_OPTION_KEYS["A"]),
            f"quiz_items[{item_index}].correct_option",
        )
        options = _normalize_quiz_options(copy.get("options"), item_index=item_index)
        _require_complete_quiz_options(options, item_index=item_index)
        _require_correct_option_in_options(copy["correct_option"], options, item_index=item_index)
        copy["options"] = options
        item_subject_id = _command_subject_id(command, copy.get("subject_id"), copy.get("notebook_id"))
        if item_subject_id:
            copy["subject_id"] = item_subject_id
            copy["notebook_id"] = item_subject_id
        copy["source_type"] = "ai_worker"
        copy["source_name"] = "QuestionGenerationGraph"
        normalized.append(copy)
    return normalized


def _require_practice_generation_terminal_shape(
    items: list[dict[str, Any]],
    generation_status: dict[str, Any],
) -> None:
    status = str(generation_status.get("status") or "").strip()
    if status == PRACTICE_GENERATION_STATUSES["NEEDS_CLARIFICATION"]:
        return
    if status == PRACTICE_GENERATION_STATUSES["FAILED"]:
        return
    if not items:
        raise ValueError("practice generation result must include quiz_items unless it needs clarification")


def _practice_generation_failure_message(message: str, errors: list[dict[str, Any]]) -> str:
    normalized_message = str(message or "").strip()
    if normalized_message:
        return normalized_message
    for error in errors:
        text = _first_text(error.get("message"), error.get("error"), error.get("detail"), error.get("reason"))
        if text:
            return text
    return "QuestionGenerationGraph 未能生成可用练习题。"


def _normalize_quiz_options(value: Any, *, item_index: int) -> list[dict[str, Any]]:
    normalized: list[dict[str, Any]] = []
    for option_index, option in enumerate(list(value or [])):
        if not isinstance(option, dict):
            raise ValueError(f"quiz_items[{item_index}].options[{option_index}] must be an object")
        if not option:
            raise ValueError(f"quiz_items[{item_index}].options[{option_index}] must be a non-empty object")
        copy = dict(option)
        copy["key"] = _normalize_quiz_option_key(
            copy.get("key"),
            f"quiz_items[{item_index}].options[{option_index}].key",
        )
        normalized.append(copy)
    return normalized


def _normalize_quiz_option_key(value: Any, field_name: str) -> str:
    normalized = str(value or "").strip().upper()
    if normalized in set(QUIZ_OPTION_KEYS.values()):
        return normalized
    raise ValueError(f"{field_name} must be one of {sorted(QUIZ_OPTION_KEYS.values())}")


def _require_correct_option_in_options(
    correct_option: str,
    options: list[dict[str, Any]],
    *,
    item_index: int,
) -> None:
    option_keys = {str(option.get("key") or "").strip().upper() for option in options}
    if option_keys and correct_option not in option_keys:
        raise ValueError(f"quiz_items[{item_index}].correct_option must match one of options.key")


def _require_complete_quiz_options(options: list[dict[str, Any]], *, item_index: int) -> None:
    expected_keys = list(QUIZ_OPTION_KEYS.values())
    option_keys = [str(option.get("key") or "").strip().upper() for option in options]
    if len(option_keys) != len(expected_keys) or set(option_keys) != set(expected_keys):
        raise ValueError(f"quiz_items[{item_index}].options must contain exactly A/B/C/D")
    blank_text_keys = [
        key
        for key, option in zip(option_keys, options, strict=False)
        if not str(option.get("text") or "").strip()
    ]
    if blank_text_keys:
        raise ValueError(f"quiz_items[{item_index}].options text must be non-empty for {blank_text_keys[0]}")


def _normalize_practice_quiz_request(
    command: AiTaskCommand,
    quiz_request: dict[str, Any],
    *,
    item_count: int,
) -> dict[str, Any]:
    normalized = dict(quiz_request or {})
    normalized["is_quiz_request"] = True
    normalized["action"] = _normalize_contract_enum(
        normalized.get("action"),
        QUIZ_REQUEST_ACTIONS,
        "quiz_request.action",
        QUIZ_REQUEST_ACTIONS["GENERATE_PRACTICE_PACK"],
    )
    normalized["intent"] = _normalize_contract_enum(
        normalized.get("intent"),
        QUIZ_REQUEST_INTENTS,
        "quiz_request.intent",
        QUIZ_REQUEST_INTENTS["QUIZ_GENERATION"],
    )
    normalized["source"] = _normalize_contract_enum(
        normalized.get("source"),
        QUIZ_REQUEST_SOURCES,
        "quiz_request.source",
        QUIZ_REQUEST_SOURCES["EXPLICIT_USER_INPUT"],
        aliases=QUIZ_REQUEST_SOURCE_ALIASES,
    )
    normalized["question_type"] = _normalize_contract_enum(
        normalized.get("question_type"),
        QUIZ_QUESTION_TYPES,
        "quiz_request.question_type",
        QUIZ_QUESTION_TYPES["SINGLE_CHOICE"],
    )
    normalized["difficulty"] = _normalize_contract_enum(
        normalized.get("difficulty"),
        QUIZ_DIFFICULTIES,
        "quiz_request.difficulty",
        QUIZ_DIFFICULTIES["ADAPTIVE"],
    )
    normalized["target_module"] = _normalize_contract_enum(
        normalized.get("target_module"),
        QUIZ_TARGET_MODULES,
        "quiz_request.target_module",
        QUIZ_TARGET_MODULES["PRACTICE"],
    )
    normalized.setdefault("topic", _first_text(normalized.get("requested_topic"), command.question))
    request_subject_id = _command_subject_id(command, normalized.get("subject_id"), normalized.get("notebook_id"))
    if request_subject_id:
        normalized["subject_id"] = request_subject_id
        normalized["notebook_id"] = request_subject_id
    if not normalized.get("count") and item_count > 0:
        normalized["count"] = item_count
    return normalized


def _normalize_practice_generation_status(
    generation_status: dict[str, Any],
    *,
    quiz_request: dict[str, Any],
    errors: list[dict[str, Any]],
    item_count: int,
) -> dict[str, Any]:
    normalized = dict(generation_status or {})
    default_status = PRACTICE_GENERATION_STATUSES["COMPLETED"]
    if _bool_value(normalized.get("needs_clarification")) or _bool_value(quiz_request.get("need_clarification")):
        default_status = PRACTICE_GENERATION_STATUSES["NEEDS_CLARIFICATION"]
    elif item_count == 0 and (
        _bool_value(normalized.get("ai_generation_failed"))
        or _bool_value(normalized.get("empty_generation"))
        or errors
    ):
        default_status = PRACTICE_GENERATION_STATUSES["FAILED"]
    elif item_count > 0 and _has_practice_generation_degradation(normalized, errors):
        default_status = PRACTICE_GENERATION_STATUSES["DEGRADED"]
    normalized_status = _normalize_contract_enum(
        normalized.get("status"),
        PRACTICE_GENERATION_STATUSES,
        "generation_status.status",
        default_status,
    )
    if item_count > 0 and default_status == PRACTICE_GENERATION_STATUSES["DEGRADED"]:
        normalized_status = PRACTICE_GENERATION_STATUSES["DEGRADED"]
    if item_count == 0 and normalized_status == PRACTICE_GENERATION_STATUSES["COMPLETED"]:
        normalized_status = default_status
    normalized["status"] = normalized_status
    return normalized


def _has_practice_generation_degradation(
    generation_status: dict[str, Any],
    errors: list[dict[str, Any]],
) -> bool:
    if errors:
        return True
    boolean_markers = (
        "ai_generation_failed",
        "empty_generation",
        "source_refs_degraded",
        "repair_degraded",
        "persist_degraded",
        "event_persist_degraded",
        "question_bank_unavailable",
    )
    if any(_bool_value(generation_status.get(marker)) for marker in boolean_markers):
        return True
    count_markers = ("fallback_count", "repair_fallback_count")
    return any(_int_value(generation_status.get(marker)) > 0 for marker in count_markers)


def _int_value(value: Any) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return 0


def _normalize_contract_enum(
    value: Any,
    constants: dict[str, str],
    field_name: str,
    default: str,
    *,
    aliases: dict[str, str] | None = None,
) -> str:
    raw = str(value or "").strip()
    if not raw:
        return default
    normalized = raw.lower()
    if aliases and normalized in aliases:
        return aliases[normalized]
    if normalized in set(constants.values()):
        return normalized
    constant_name = raw.upper().replace("-", "_").replace(" ", "_")
    if constant_name in constants:
        return constants[constant_name]
    raise ValueError(f"{field_name} must be one of {sorted(constants.values())}")


def _invoke_existing_practice_generation_runtime(command: AiTaskCommand):
    _ensure_backend_on_path()
    from app.application.practice.pack_service import create_pack_from_request  # type: ignore

    payload = command.payload or {}
    context = dict(payload.get("context") or {}) if isinstance(payload.get("context"), dict) else dict(payload)
    if command.chat_model:
        context["model_name"] = command.chat_model
    return create_pack_from_request(
        user_id=command.user_id,
        session_id=command.session_id,
        subject_id=_command_subject_id(command),
        request_text=str(payload.get("request_text") or payload.get("question") or command.question),
        current_practice_question=_dict_or_none(payload.get("current_practice_question")),
        last_practice_pack=[
            dict(item)
            for item in list(payload.get("last_practice_pack") or [])
            if isinstance(item, dict)
        ],
        context=context,
        model_name=command.chat_model,
        persist_generated_facts=False,
    )


def _run_existing_mastery_evaluation(command: AiTaskCommand) -> AiTaskResult:
    graph_result = _invoke_existing_mastery_evaluation_runtime(command)
    mastery_updates = _normalize_mastery_context_objects(command, graph_result.get("mastery_updates"))
    mastery_snapshots = _normalize_mastery_context_objects(command, graph_result.get("mastery_snapshots"))
    next_actions = _normalize_mastery_context_objects(
        command,
        graph_result.get("next_learning_actions") or graph_result.get("next_actions"),
    )
    recommendations = _normalize_mastery_context_sequence(command, graph_result.get("recommendations"))
    final_response = dict(graph_result.get("final_response") or {})
    answer = str(final_response.get("final_answer") or final_response.get("answer") or "")
    if not answer:
        answer = "MasteryEvaluationGraph 已完成掌握度评估。"
    final_response.update(
        {
            "question_type": final_response.get("question_type") or CHAT_RESPONSE_QUESTION_TYPES["MASTERY_EVALUATION"],
            "route": final_response.get("route") or CHAT_RESPONSE_ROUTES["MASTERY"],
            "final_answer": answer,
            "answer": answer,
            "mastery_updates": mastery_updates,
            "mastery_snapshots": mastery_snapshots,
            "mastery_snapshot_ids": list(graph_result.get("mastery_snapshot_ids") or []),
            "next_actions": next_actions,
            "recommendations": recommendations,
            "errors": list(graph_result.get("errors") or []),
            "source_usage": command.source_policy.value,
            "primary_model_id": command.chat_model or "",
        }
    )
    # The graph state keeps consumed input learning_events around. Only events
    # newly emitted by MasteryEvaluationGraph should be returned to Java for
    # persistence; echoing consumed inputs would re-publish already durable facts.
    learning_events = _normalize_mastery_output_learning_events(command, graph_result)
    return AiTaskResult(
        task_id=command.task_id,
        status=AiTaskResultStatus.COMPLETED,
        final_response=final_response,
        learning_events=learning_events,
        metrics={
            "request_id": command.request_id,
            "runtime": "mastery_evaluation_graph",
            "chat_model": command.chat_model or "",
            "mastery_update_count": len(mastery_updates),
            "learning_event_count": len(learning_events),
            "raw_learning_event_count": len(_dict_list(graph_result.get("output_learning_events"))),
        },
    )


def _normalize_mastery_output_learning_events(
    command: AiTaskCommand,
    graph_result: dict[str, Any],
) -> list[dict[str, Any]]:
    normalized_events: list[dict[str, Any]] = []
    for index, event in enumerate(_dict_list(graph_result.get("output_learning_events"))):
        event_type = _canonical_event_type(_first_text(event.get("event_type"), event.get("eventType")))
        if event_type not in MASTERY_OUTPUT_EVENT_TYPES:
            continue
        payload = _dict_or_empty(event.get("payload"))
        user_id = _first_text(command.user_id, event.get("user_id"), event.get("userId"), payload.get("user_id"))
        if not user_id:
            continue
        concept_id = _first_text(event.get("concept_id"), event.get("conceptId"), payload.get("concept_id"), payload.get("conceptId"))
        subject_id = _command_subject_id(
            command,
            event.get("subject_id"),
            event.get("subjectId"),
            payload.get("subject_id"),
            payload.get("notebook_id"),
        )
        session_id = _first_text(command.session_id, event.get("session_id"), event.get("sessionId"), payload.get("session_id"), payload.get("sessionId"))
        hash_key = _first_text(event.get("hash_key"), event.get("hashKey"), payload.get("hash_key"), payload.get("hashKey"))
        normalized = dict(event)
        for alias in ("eventType", "userId", "subjectId", "conceptId", "sessionId", "notebookId", "hashKey"):
            normalized.pop(alias, None)
        normalized.pop("session_id", None)
        normalized.pop("notebook_id", None)
        normalized["event_type"] = event_type
        normalized["user_id"] = user_id
        normalized["payload"] = payload
        normalized["id"] = _first_text(
            event.get("id"),
            event.get("event_id"),
            event.get("eventId"),
            f"{command.task_id}:{event_type}:{user_id}:{concept_id}:{index}",
        )
        normalized["graph_run_id"] = _first_text(event.get("graph_run_id"), event.get("graphRunId"), command.task_id)
        if concept_id:
            normalized["concept_id"] = concept_id
            payload.setdefault("concept_id", concept_id)
        if subject_id:
            normalized["subject_id"] = subject_id
            payload["subject_id"] = subject_id
            payload["notebook_id"] = subject_id
        if session_id:
            payload["session_id"] = session_id
        if hash_key:
            normalized["hash_key"] = hash_key
            payload["hash_key"] = hash_key
        for alias in ("userId", "subjectId", "conceptId", "sessionId", "notebookId", "hashKey"):
            payload.pop(alias, None)
        payload["user_id"] = user_id
        normalized_events.append(normalized)
    return normalized_events


def _normalize_mastery_context_objects(command: AiTaskCommand, value: Any) -> list[dict[str, Any]]:
    return [_normalize_mastery_context_object(command, item) for item in _dict_list(value)]


def _normalize_mastery_context_sequence(command: AiTaskCommand, value: Any) -> list[Any]:
    normalized_items: list[Any] = []
    for item in list(value or []):
        if isinstance(item, dict):
            normalized_items.append(_normalize_mastery_context_object(command, item))
        else:
            normalized_items.append(item)
    return normalized_items


def _normalize_mastery_context_object(command: AiTaskCommand, item: dict[str, Any]) -> dict[str, Any]:
    subject_id = _command_subject_id(command)
    normalized = dict(item)
    normalized.pop("userId", None)
    normalized.pop("subjectId", None)
    normalized["user_id"] = command.user_id
    if subject_id:
        normalized["subject_id"] = subject_id
    if "session_id" in normalized or "sessionId" in normalized:
        normalized.pop("sessionId", None)
        normalized["session_id"] = command.session_id
    payload = _dict_or_none(normalized.get("payload"))
    if payload is not None:
        payload.pop("userId", None)
        payload.pop("subjectId", None)
        payload["user_id"] = command.user_id
        if subject_id:
            payload["subject_id"] = subject_id
        if "session_id" in payload or "sessionId" in payload:
            payload.pop("sessionId", None)
            payload["session_id"] = command.session_id
        normalized["payload"] = payload
    return normalized


def _canonical_event_type(value: Any) -> str:
    text = str(value or "").strip()
    if not text:
        return ""
    text = re.sub(r"(?<!^)(?=[A-Z])", "_", text)
    return text.strip().lower().replace(".", "_").replace("-", "_").replace(" ", "_")


def _invoke_existing_mastery_evaluation_runtime(command: AiTaskCommand) -> dict[str, Any]:
    _ensure_backend_on_path()
    from app.orchestration.graphs.mastery.graph import build_graph  # type: ignore

    payload = command.payload or {}
    state = {
        "run_id": command.task_id,
        "user_id": command.user_id,
        "thread_id": command.session_id,
        "notebook_id": command.notebook_id,
        "graph_type": "mastery",
        "source_policy": command.source_policy.value,
        "user_message": command.question,
        "learning_events": _normalize_mastery_input_learning_events(command, payload.get("learning_events")),
        "attempt_payloads": _attempt_payloads_from_command(command),
        "history_snapshots": _dict_list(payload.get("history_snapshots")),
        "consumed_signal_ids": [
            str(item)
            for item in list(payload.get("consumed_signal_ids") or payload.get("consumed_event_ids") or [])
        ],
    }
    return build_graph().compile().invoke(state)


def _normalize_mastery_input_learning_events(command: AiTaskCommand, value: Any) -> list[dict[str, Any]]:
    normalized_events: list[dict[str, Any]] = []
    for index, event in enumerate(_dict_list(value)):
        event_type = _mastery_input_event_type(_first_text(event.get("event_type"), event.get("eventType")))
        if not event_type:
            continue
        payload = _dict_or_empty(event.get("payload"))
        user_id = _first_text(command.user_id, event.get("user_id"), event.get("userId"), payload.get("user_id"))
        if not user_id:
            continue
        concept_id = _first_text(
            event.get("concept_id"),
            event.get("conceptId"),
            payload.get("concept_id"),
            payload.get("conceptId"),
            payload.get("knowledge_point"),
        )
        subject_id = _command_subject_id(
            command,
            event.get("subject_id"),
            event.get("subjectId"),
            payload.get("subject_id"),
            payload.get("notebook_id"),
        )
        normalized = dict(event)
        normalized.pop("eventType", None)
        normalized.pop("userId", None)
        normalized.pop("subjectId", None)
        normalized["event_type"] = event_type
        normalized["user_id"] = user_id
        normalized["payload"] = payload
        normalized["id"] = _first_text(
            event.get("id"),
            event.get("event_id"),
            event.get("eventId"),
            f"{command.task_id}:input:{event_type}:{user_id}:{index}",
        )
        normalized["graph_run_id"] = _first_text(event.get("graph_run_id"), event.get("graphRunId"), command.task_id)
        if concept_id:
            normalized["concept_id"] = concept_id
            payload.setdefault("concept_id", concept_id)
        if subject_id:
            normalized["subject_id"] = subject_id
            payload["subject_id"] = subject_id
        payload["user_id"] = user_id
        hash_key = _first_text(event.get("hash_key"), event.get("hashKey"), payload.get("hash_key"), payload.get("hashKey"))
        if hash_key:
            normalized["hash_key"] = hash_key
            payload.setdefault("hash_key", hash_key)
        normalized_events.append(normalized)
    return normalized_events


def _mastery_input_event_type(value: Any) -> str:
    event_type = _canonical_event_type(value)
    if event_type in MASTERY_INPUT_EVENT_TYPES:
        return event_type
    return MASTERY_INPUT_EVENT_TYPE_ALIASES.get(event_type, "")


def _attempt_payloads_from_command(command: AiTaskCommand) -> list[dict[str, Any]]:
    payload = command.payload or {}
    explicit = _dict_list(payload.get("attempt_payloads"))
    if explicit:
        return [_normalize_attempt_payload(command, attempt) for attempt in explicit]
    attempt = _dict_or_none(payload.get("attempt"))
    if attempt is not None:
        return [_normalize_attempt_payload(command, attempt)]
    if "is_correct" not in payload and "score" not in payload and "selected_option" not in payload:
        return []
    concept_id = _first_text(
        payload.get("concept_id"),
        payload.get("knowledge_point"),
        payload.get("concept_name"),
        payload.get("question_id"),
    )
    is_correct = _bool_value(payload.get("is_correct", payload.get("correct")))
    return [
        _normalize_attempt_payload(
            command,
            {
                "attempt_id": _first_text(payload.get("attempt_id"), payload.get("id"), command.task_id),
                "concept_id": concept_id,
                "knowledge_point": _first_text(payload.get("knowledge_point"), concept_id),
                "question_id": _first_text(payload.get("question_id")),
                "is_correct": is_correct,
                "score": payload.get("score", 1.0 if is_correct else 0.0),
            },
        )
    ]


def _normalize_attempt_payload(command: AiTaskCommand, attempt: dict[str, Any]) -> dict[str, Any]:
    normalized = dict(attempt)
    subject_id = _command_subject_id(command, normalized.get("subject_id"), normalized.get("notebook_id"))
    normalized["attempt_id"] = _first_text(normalized.get("attempt_id"), normalized.get("id"), command.task_id)
    normalized["user_id"] = command.user_id
    normalized["session_id"] = command.session_id
    if subject_id:
        normalized["subject_id"] = subject_id
    return normalized


def _dump_model(value: Any) -> dict[str, Any]:
    if value is None:
        return {}
    if isinstance(value, dict):
        return dict(value)
    if hasattr(value, "model_dump"):
        return value.model_dump(mode="json")
    return dict(value) if hasattr(value, "items") else {}


def _dict_or_none(value: Any) -> dict[str, Any] | None:
    return dict(value) if isinstance(value, dict) else None


def _dict_list(value: Any) -> list[dict[str, Any]]:
    return [dict(item) for item in list(value or []) if isinstance(item, dict)]


def _first_text(*values: Any) -> str:
    for value in values:
        text = str(value or "").strip()
        if text:
            return text
    return ""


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


def _ensure_backend_on_path() -> None:
    ensure_backend_on_path()


def _evidence_refs(final_state: dict[str, Any]) -> list[str]:
    refs: list[str] = []
    for item in _evidence_objects(final_state):
        ref = _evidence_ref(item)
        if ref:
            refs.append(ref)
    return refs


def _safe_error_reason(exc: Exception) -> str:
    text = f"{exc.__class__.__name__} {exc}".lower()
    if "timeout" in text:
        return "timeout"
    if any(token in text for token in ("401", "403", "429", "model", "connection", "dns")):
        return "model_unavailable"
    return "workflow_error"


def _safe_error_message(exc: Exception) -> str:
    if os.getenv("AI_WORKER_DEBUG_ERRORS", "").lower() in {"1", "true", "yes", "on"}:
        return f"{exc.__class__.__name__}: {exc}"
    return "Python AI Worker 未能完成本轮任务。"
