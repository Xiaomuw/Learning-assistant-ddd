from __future__ import annotations

import json
import logging
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlparse

from .backend_bridge import ensure_backend_on_path
from .generated_contracts import (
    AI_WORKER_HEALTH_STATUSES,
    AiWorkerHealth,
    EvidenceChunk,
    RetrievalContext,
    build_internal_api_request,
)


LOGGER = logging.getLogger(__name__)
DEFAULT_HOST = "0.0.0.0"
DEFAULT_PORT = 8201


def _contract_get_path(operation_id: str) -> str:
    return _contract_get_route(operation_id)[0]


def _contract_get_route(operation_id: str) -> tuple[str, int]:
    request_spec = build_internal_api_request(operation_id)
    method = str(request_spec["method"]).upper()
    if method != "GET":
        raise RuntimeError(
            f"internal operation {operation_id} must be GET for ai-worker HTTP routing, got {method}"
        )
    success_statuses = request_spec.get("success_statuses") or []
    if len(success_statuses) != 1:
        raise RuntimeError(
            f"internal operation {operation_id} must declare exactly one success status "
            f"for ai-worker HTTP routing, got {success_statuses}"
        )
    return str(request_spec["path"]), int(success_statuses[0])


AI_WORKER_HEALTH_PATH, AI_WORKER_HEALTH_SUCCESS_STATUS = _contract_get_route("getAiWorkerHealth")
AI_WORKER_VECTOR_SEARCH_PATH, AI_WORKER_VECTOR_SEARCH_SUCCESS_STATUS = _contract_get_route("searchAiWorkerPgvector")


def search_vector_chunks(*, notebook_id: str, user_id: str, query: str, top_k: int) -> RetrievalContext:
    ensure_backend_on_path()
    from app.services.rag.vector_store import search_documents  # type: ignore

    normalized_notebook_id = str(notebook_id or "").strip()
    normalized_user_id = str(user_id or "").strip()
    bounded_top_k = max(1, min(int(top_k or 5), 20))
    docs = search_documents(
        query=str(query or "").strip(),
        top_k=bounded_top_k,
        subject_id=normalized_notebook_id,
        user_id=normalized_user_id or None,
    )
    chunks: list[EvidenceChunk] = [
        _chunk_from_doc(doc, notebook_id=normalized_notebook_id, user_id=normalized_user_id)
        for doc in docs
    ]
    return {
        "notebook_id": normalized_notebook_id,
        "chunks": chunks,
        "metadata": {
            "provider": "ai-worker-pgvector",
            "retrieval_runtime": "pgvector",
            "chunk_count": len(chunks),
        },
    }


def health_payload() -> AiWorkerHealth:
    payload: AiWorkerHealth = {"status": AI_WORKER_HEALTH_STATUSES["OK"]}
    try:
        ensure_backend_on_path()
        from app.services.rag.embeddings import describe_embedding_model_readiness  # type: ignore

        payload.update(describe_embedding_model_readiness())
    except Exception as exc:  # noqa: BLE001 - health must stay available without backend config
        payload.update(
            {
                "embedding_model_ready": False,
                "embedding_model_error": exc.__class__.__name__,
            }
        )
    embedding_ready = _bool_value(payload.get("embedding_model_ready"))
    if embedding_ready is not None:
        payload["embedding_model_ready"] = embedding_ready
        if not embedding_ready:
            payload["status"] = AI_WORKER_HEALTH_STATUSES["DEGRADED"]
    return payload


def maybe_start_internal_http_server() -> threading.Thread | None:
    if os.getenv("AI_WORKER_INTERNAL_HTTP_ENABLED", "true").strip().lower() not in {"1", "true", "yes", "on"}:
        return None
    host = os.getenv("AI_WORKER_INTERNAL_HTTP_HOST", DEFAULT_HOST)
    port = int(os.getenv("AI_WORKER_INTERNAL_HTTP_PORT", str(DEFAULT_PORT)))
    server = ThreadingHTTPServer((host, port), _VectorSearchHandler)
    thread = threading.Thread(target=server.serve_forever, name="ai-worker-internal-http", daemon=True)
    thread.start()
    LOGGER.info("ai-worker internal HTTP server listening on %s:%s", host, port)
    return thread


class _VectorSearchHandler(BaseHTTPRequestHandler):
    server_version = "LearningAiWorkerInternal/0.1"

    def do_GET(self) -> None:  # noqa: N802 - stdlib handler API
        parsed = urlparse(self.path)
        if parsed.path in {"/health", AI_WORKER_HEALTH_PATH}:
            self._send_json(AI_WORKER_HEALTH_SUCCESS_STATUS, health_payload())
            return
        if parsed.path != AI_WORKER_VECTOR_SEARCH_PATH:
            self._send_json(404, {"error": "not_found"})
            return
        params = parse_qs(parsed.query)
        try:
            payload = search_vector_chunks(
                notebook_id=_first(params, "notebook_id"),
                user_id=_first(params, "user_id"),
                query=_first(params, "query"),
                top_k=int(_first(params, "top_k") or "5"),
            )
            self._send_json(AI_WORKER_VECTOR_SEARCH_SUCCESS_STATUS, payload)
        except Exception as exc:  # noqa: BLE001 - internal caller needs structured error
            LOGGER.warning("vector search failed: %s: %s", exc.__class__.__name__, exc)
            self._send_json(500, {"error": "vector_search_failed", "reason": exc.__class__.__name__})

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - stdlib signature
        LOGGER.debug("ai-worker internal http: " + format, *args)

    def _send_json(self, status: int, payload: RetrievalContext | dict[str, Any]) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def _chunk_from_doc(doc: dict[str, Any], *, notebook_id: str, user_id: str) -> EvidenceChunk:
    metadata = dict(doc.get("metadata") or {})
    doc_id = _text(metadata.get("chunk_id") or metadata.get("vector_id") or doc.get("doc_id"))
    source_type = _text(metadata.get("source_type") or metadata.get("doc_type") or "notebook")
    source_id = _text(metadata.get("java_source_id") or metadata.get("source_id") or metadata.get("source"))
    retrieval_runtime = "pgvector"
    if metadata.get("retrieval_source") == "keyword_fallback":
        retrieval_runtime = "keyword_fallback"
    if notebook_id:
        metadata.setdefault("subject_id", notebook_id)
        metadata.setdefault("notebook_id", notebook_id)
    if user_id and source_type in {"url", "pdf"}:
        metadata.setdefault("user_id", user_id)
    return {
        "id": doc_id,
        "source_type": source_type,
        "source_id": source_id,
        "text": _text(doc.get("content")),
        "score": float(doc.get("score") or 0.0),
        "metadata": {
            **metadata,
            "retrieval_runtime": retrieval_runtime,
        },
    }


def _first(params: dict[str, list[str]], key: str) -> str:
    values = params.get(key) or []
    return str(values[0] if values else "").strip()


def _text(value: Any) -> str:
    return str(value or "").strip()


def _bool_value(value: Any) -> bool | None:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return value != 0
    if isinstance(value, str):
        normalized = value.strip().lower()
        if normalized in {"1", "true", "yes", "y", "on"}:
            return True
        if normalized in {"0", "false", "no", "n", "off", ""}:
            return False
    return None
