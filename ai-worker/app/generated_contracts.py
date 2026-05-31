from __future__ import annotations

import sys
from pathlib import Path


def _ensure_generated_contracts_on_path() -> None:
    current = Path(__file__).resolve()
    candidates = (current.parents[1], current.parents[2], Path.cwd())
    for candidate in candidates:
        generated = candidate / "contracts" / "generated" / "python"
        if (generated / "contracts.py").exists() and (generated / "runtime.py").exists():
            value = str(candidate)
            if value not in sys.path:
                sys.path.insert(0, value)
            return
    raise ImportError("contracts/generated/python contracts/runtime are not available to ai-worker")


_ensure_generated_contracts_on_path()

from contracts.generated.python.contracts import (  # noqa: E402
    AiQuizItem,
    AiQuizOption,
    AiWorkerHealth,
    EmbeddingBacklog,
    EmbeddingChunk,
    EmbeddingReadyRequest,
    EvidenceChunk,
    RetrievalContext,
)
from contracts.generated.python.runtime import (  # noqa: E402
    AI_TASK_CHANNELS,
    AI_TASK_RESULT_STATUSES,
    AI_TASK_TYPES,
    AI_WORKER_HEALTH_STATUSES,
    CHAT_RESPONSE_QUESTION_TYPES,
    CHAT_RESPONSE_ROUTES,
    EMBEDDING_CHUNK_STATUSES,
    INTERNAL_API_OPERATIONS,
    LANGSMITH_HEALTH_STATUSES,
    LEARNING_EVENT_TYPES,
    PRACTICE_GENERATION_STATUSES,
    QUIZ_DIFFICULTIES,
    QUIZ_OPTION_KEYS,
    QUIZ_QUESTION_TYPES,
    QUIZ_REQUEST_ACTIONS,
    QUIZ_REQUEST_INTENTS,
    QUIZ_REQUEST_SOURCES,
    QUIZ_TARGET_MODULES,
    SOURCE_POLICIES,
    USER_STATUSES,
    ai_task_exchange,
    ai_task_routing_key,
    build_internal_api_request,
    build_internal_api_path,
    build_public_api_request,
    build_public_service_api_path,
    build_public_service_api_request,
)


__all__ = [
    "AiQuizItem",
    "AiQuizOption",
    "AiWorkerHealth",
    "EmbeddingBacklog",
    "EmbeddingChunk",
    "EmbeddingReadyRequest",
    "EvidenceChunk",
    "RetrievalContext",
    "AI_TASK_CHANNELS",
    "AI_TASK_RESULT_STATUSES",
    "AI_TASK_TYPES",
    "AI_WORKER_HEALTH_STATUSES",
    "CHAT_RESPONSE_QUESTION_TYPES",
    "CHAT_RESPONSE_ROUTES",
    "EMBEDDING_CHUNK_STATUSES",
    "INTERNAL_API_OPERATIONS",
    "LANGSMITH_HEALTH_STATUSES",
    "LEARNING_EVENT_TYPES",
    "PRACTICE_GENERATION_STATUSES",
    "QUIZ_DIFFICULTIES",
    "QUIZ_OPTION_KEYS",
    "QUIZ_QUESTION_TYPES",
    "QUIZ_REQUEST_ACTIONS",
    "QUIZ_REQUEST_INTENTS",
    "QUIZ_REQUEST_SOURCES",
    "QUIZ_TARGET_MODULES",
    "SOURCE_POLICIES",
    "USER_STATUSES",
    "ai_task_exchange",
    "ai_task_routing_key",
    "build_internal_api_request",
    "build_internal_api_path",
    "build_public_api_request",
    "build_public_service_api_path",
    "build_public_service_api_request",
]
