from __future__ import annotations

from uuid import uuid4

from loguru import logger

from app.domains.memory.service import build_request_context
from app.infrastructure.db.repositories.subjects import get_subject_record
from app.orchestration.graphs.shared.schemas import SourcePolicy
from app.services.runtime_models import resolve_active_chat_model
from app.shared.schemas.subject import DEFAULT_SUBJECTS, normalize_subject_id
from app.shared.schemas.state import AgentState


def build_initial_state(
    *,
    user_id: str,
    session_id: str,
    question: str,
    subject_id: str,
    request_mode: str,
    thinking_mode: bool = False,
    allow_web: bool = False,
    source_policy: str | None = None,
    client_request_id: str | None = None,
    request_id: str | None = None,
    model_name: str | None = None,
    prefetched_evidence: list[dict] | None = None,
    max_repair_count: int | None = None,
) -> AgentState:
    """Build the LangGraph state for a chat turn."""
    context = build_request_context(user_id, session_id)
    normalized_subject_id = normalize_subject_id(subject_id)
    subject = get_subject_record(normalized_subject_id)
    fallback_subject = DEFAULT_SUBJECTS[0]
    subject_name = subject.name if subject else str(fallback_subject["name"])
    subject_description = subject.description if subject else str(fallback_subject["description"])
    normalized_client_request_id = str(client_request_id or "").strip()
    normalized_request_id = str(request_id or "").strip()
    message_id = normalized_client_request_id or normalized_request_id or str(uuid4())
    normalized_request_id = normalized_request_id or message_id
    normalized_source_policy = _normalize_source_policy(source_policy)
    effective_allow_web = bool(allow_web) and normalized_source_policy != SourcePolicy.NOTEBOOK_ONLY.value

    initial_state: AgentState = {
        "user_id": user_id,
        "session_id": session_id,
        "message_id": message_id,
        "request_id": normalized_request_id,
        "client_request_id": normalized_client_request_id,
        "subject_id": normalized_subject_id,
        "subject_name": subject_name,
        "subject_description": subject_description,
        "question": question,
        "request_mode": request_mode,
        "thinking_mode": thinking_mode,
        "allow_web": effective_allow_web,
        "web_search_requested": effective_allow_web,
        "memory": context["memory"],
        "user_style_name": "",
        "user_style_prompt": "",
        "short_term_messages": context["short_term_messages"],
        "short_term_context": context["short_term_context"],
        "session_memory": context["session_memory"],
        "session_memory_context": context["session_memory_context"],
        "long_term_context": context["long_term_context"],
        "model_name": str(model_name or "").strip() or resolve_active_chat_model(),
    }
    evidence = [dict(item) for item in list(prefetched_evidence or []) if isinstance(item, dict)]
    if evidence:
        initial_state["evidence"] = evidence
        initial_state["retrieval_context"] = {
            "source": "java_knowledge_service",
            "prefetched": True,
            "evidence_count": len(evidence),
        }
    if max_repair_count is not None:
        initial_state["max_repair_count"] = max(0, int(max_repair_count))
    if normalized_source_policy:
        initial_state["source_policy"] = normalized_source_policy
    elif effective_allow_web:
        initial_state["source_policy"] = SourcePolicy.NOTEBOOK_PLUS_EXTERNAL.value
    logger.info(
        f"📋 初始 State 构建完成 | user={user_id} | subject={subject_name} | "
        f"short_term_messages={len(context['short_term_messages'])} | "
        f"session_topic={context['session_memory'].get('active_topic', '') or 'n/a'} | "
        f"long_term_topics={len(context['memory'].get('recent_topics', []))}"
    )
    return initial_state


def _normalize_source_policy(value: str | None) -> str:
    candidate = str(value or "").strip()
    if candidate in {item.value for item in SourcePolicy}:
        return candidate
    return ""
