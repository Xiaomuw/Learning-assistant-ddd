from __future__ import annotations

import argparse
import json
import logging
import os
import threading
import time
from collections.abc import Callable
from typing import Any, cast
from urllib import error, request

from .backend_bridge import ensure_backend_on_path
from .generated_contracts import (
    EMBEDDING_CHUNK_STATUSES,
    EmbeddingBacklog,
    EmbeddingChunk,
    EmbeddingReadyRequest,
    build_internal_api_request,
)


DEFAULT_KNOWLEDGE_SERVICE_URL = "http://localhost:8102"
LOGGER = logging.getLogger(__name__)


def rebuild_pending_embeddings(
    *,
    knowledge_service_url: str | None = None,
    notebook_id: str | None = None,
    limit: int = 100,
    timeout_seconds: float = 5.0,
    dry_run: bool = False,
) -> dict[str, Any]:
    base_url = _base_url(knowledge_service_url)
    chunks = _fetch_backlog(
        base_url,
        notebook_id=str(notebook_id or "").strip(),
        limit=limit,
        timeout_seconds=timeout_seconds,
    )
    summary: dict[str, Any] = {
        "pending": len(chunks),
        "written": 0,
        "marked_ready": 0,
        "failed": 0,
        "dry_run": dry_run,
        "collections": {},
        "errors": [],
    }
    if dry_run or not chunks:
        return summary

    embedding_function, resolve_collection_name, upsert_embedding_rows = _load_vector_runtime()
    grouped = _group_chunks(chunks, resolve_collection_name)
    for collection_name, collection_chunks in grouped.items():
        try:
            embeddings = embedding_function.embed_documents([chunk["text"] for chunk in collection_chunks])
            if len(embeddings) != len(collection_chunks):
                summary["failed"] += len(collection_chunks)
                summary["errors"].append(
                    f"{collection_name}: embedding_count_mismatch: got {len(embeddings)} for {len(collection_chunks)}"
                )
                continue
            rows = [
                {
                    "custom_id": chunk["vector_id"],
                    "embedding": embeddings[index],
                    "document": chunk["text"],
                    "metadata": chunk["metadata"],
                }
                for index, chunk in enumerate(collection_chunks)
            ]
            written = upsert_embedding_rows(collection_name, rows)
            summary["written"] += int(written)
            summary["collections"][collection_name] = int(written)
            if int(written) != len(collection_chunks):
                summary["failed"] += len(collection_chunks)
                summary["errors"].append(
                    f"{collection_name}: partial_pgvector_upsert: wrote {int(written)} of {len(collection_chunks)}"
                )
                continue
            for chunk in collection_chunks:
                _mark_ready(
                    base_url,
                    chunk_id=chunk["id"],
                    vector_id=chunk["vector_id"],
                    embedding_model=_embedding_model(chunk),
                    metadata={
                        "collection": collection_name,
                        "embedding_status": EMBEDDING_CHUNK_STATUSES["READY"],
                        "source": "java_knowledge_service",
                    },
                    timeout_seconds=timeout_seconds,
                )
                summary["marked_ready"] += 1
        except Exception as exc:  # noqa: BLE001 - rebuild must continue on the next loop
            summary["failed"] += len(collection_chunks)
            summary["errors"].append(f"{collection_name}: {exc.__class__.__name__}: {exc}")
    return summary


def maybe_start_background_rebuilder() -> threading.Thread | None:
    if not _truthy(os.getenv("KNOWLEDGE_EMBEDDING_REBUILD_ENABLED", "false")):
        return None
    thread = threading.Thread(target=rebuild_loop, name="knowledge-embedding-rebuild", daemon=True)
    thread.start()
    return thread


def rebuild_loop(stop_event: threading.Event | None = None) -> None:
    stop_event = stop_event or threading.Event()
    initial_delay = float(os.getenv("KNOWLEDGE_EMBEDDING_REBUILD_INITIAL_DELAY_SECONDS", "10"))
    interval = float(os.getenv("KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS", "30"))
    limit = int(os.getenv("KNOWLEDGE_EMBEDDING_REBUILD_LIMIT", "100"))
    timeout_seconds = float(os.getenv("KNOWLEDGE_EMBEDDING_REBUILD_TIMEOUT_SECONDS", "5"))
    last_skip_reason = ""
    if initial_delay > 0:
        stop_event.wait(initial_delay)
    while not stop_event.is_set():
        try:
            embedding_ready, skip_reason = _embedding_runtime_ready()
            if embedding_ready:
                last_skip_reason = ""
                rebuild_pending_embeddings(limit=limit, timeout_seconds=timeout_seconds)
            elif skip_reason != last_skip_reason:
                LOGGER.info("knowledge embedding rebuild skipped: %s", skip_reason)
                last_skip_reason = skip_reason
        except Exception as exc:  # noqa: BLE001 - background rebuild must not stop RabbitMQ consumption
            LOGGER.warning("knowledge embedding rebuild pass failed: %s: %s", exc.__class__.__name__, exc)
        stop_event.wait(max(1.0, interval))


def _fetch_backlog(
    base_url: str,
    *,
    notebook_id: str,
    limit: int,
    timeout_seconds: float,
) -> list[EmbeddingChunk]:
    query = {"limit": str(max(1, min(limit, 500)))}
    if notebook_id:
        query["notebook_id"] = notebook_id
    request_spec = build_internal_api_request("listKnowledgeEmbeddingBacklog", query=query)
    payload = cast(
        EmbeddingBacklog,
        _request_json(
            cast(str, request_spec["method"]),
            f"{base_url}{request_spec['path']}",
            expected_success_statuses=_success_statuses(request_spec),
            timeout_seconds=timeout_seconds,
        ),
    )
    return [cast(EmbeddingChunk, dict(item)) for item in list(payload.get("chunks") or []) if isinstance(item, dict)]


def _mark_ready(
    base_url: str,
    *,
    chunk_id: str,
    vector_id: str,
    embedding_model: str,
    metadata: dict[str, Any],
    timeout_seconds: float,
) -> EmbeddingChunk:
    payload: EmbeddingReadyRequest = {
        "vector_id": vector_id,
        "embedding_model": embedding_model,
        "metadata": metadata,
    }
    request_spec = build_internal_api_request(
        "markKnowledgeEmbeddingReady",
        {"chunk_id": chunk_id},
        body=payload,
    )
    return cast(
        EmbeddingChunk,
        _request_json(
            cast(str, request_spec["method"]),
            f"{base_url}{request_spec['path']}",
            payload=cast(dict[str, Any], request_spec["body"]),
            expected_success_statuses=_success_statuses(request_spec),
            timeout_seconds=timeout_seconds,
        ),
    )


def _load_vector_runtime() -> tuple[Any, Callable[..., str], Callable[[str, list[dict[str, Any]]], int]]:
    ensure_backend_on_path()
    from app.services.rag.embeddings import get_embedding_function  # type: ignore
    from app.services.rag.vector_store import resolve_effective_collection_name, upsert_embedding_rows  # type: ignore

    return get_embedding_function(), resolve_effective_collection_name, upsert_embedding_rows


def _embedding_runtime_ready() -> tuple[bool, str]:
    try:
        ensure_backend_on_path()
        from app.services.rag.embeddings import describe_embedding_model_readiness  # type: ignore

        readiness = describe_embedding_model_readiness()
    except Exception as exc:  # noqa: BLE001 - background loop should degrade until config is fixed
        return False, f"embedding_readiness_check_failed:{exc.__class__.__name__}"
    if _bool_value(readiness.get("embedding_model_ready")) is True:
        return True, ""
    reason = _text(readiness.get("embedding_model_error")) or "embedding_model_not_ready"
    return False, reason


def _group_chunks(chunks: list[EmbeddingChunk], resolve_collection_name: Callable[..., str]) -> dict[str, list[dict[str, Any]]]:
    grouped: dict[str, list[dict[str, Any]]] = {}
    for raw_chunk in chunks:
        chunk = _normalize_chunk(raw_chunk)
        if not chunk["id"] or not chunk["text"]:
            continue
        collection_name = resolve_collection_name(
            subject_id=chunk["notebook_id"],
            user_id=chunk["metadata"].get("user_id") or None,
        )
        grouped.setdefault(collection_name, []).append(chunk)
    return grouped


def _normalize_chunk(raw_chunk: EmbeddingChunk | dict[str, Any]) -> dict[str, Any]:
    metadata = dict(raw_chunk.get("metadata") or {})
    chunk_id = _text(raw_chunk.get("id"))
    notebook_id = _text(raw_chunk.get("notebook_id") or metadata.get("subject_id"))
    source_type = _text(raw_chunk.get("source_type") or metadata.get("doc_type") or "notebook")
    source_id = _text(raw_chunk.get("source_id") or metadata.get("source_id"))
    vector_id = _text(raw_chunk.get("vector_id") or metadata.get("vector_id") or chunk_id)
    metadata.setdefault("source_id", source_id)
    metadata.setdefault("doc_type", source_type)
    metadata.update(
        {
            "id": chunk_id,
            "chunk_id": chunk_id,
            "java_source_id": source_id,
            "vector_id": vector_id,
            "subject_id": notebook_id,
            "notebook_id": notebook_id,
            "source_type": source_type,
            "embedding_status": EMBEDDING_CHUNK_STATUSES["PENDING"],
            "rebuild_source": "java_knowledge_service",
        }
    )
    source_owner_id = _source_owner_id(source_id)
    if source_type != "notebook" and not _text(metadata.get("user_id")) and source_owner_id:
        metadata["user_id"] = source_owner_id
    return {
        "id": chunk_id,
        "notebook_id": notebook_id,
        "source_type": source_type,
        "source_id": source_id,
        "vector_id": vector_id,
        "text": _text(raw_chunk.get("text")),
        "metadata": metadata,
    }


def _request_json(
    method: str,
    url: str,
    *,
    payload: dict[str, Any] | None = None,
    expected_success_statuses: list[int] | tuple[int, ...] | None = None,
    timeout_seconds: float,
) -> dict[str, Any]:
    data = None if payload is None else json.dumps(payload, ensure_ascii=False).encode("utf-8")
    headers = {"Accept": "application/json"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = request.Request(url, data=data, headers=headers, method=method)
    try:
        with request.urlopen(req, timeout=timeout_seconds) as response:
            status_code = int(getattr(response, "status", response.getcode()))
            body = response.read().decode("utf-8")
    except error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"knowledge-service returned HTTP {exc.code}: {body[:500]}") from exc
    expected_statuses = list(expected_success_statuses or [])
    if expected_statuses and status_code not in expected_statuses:
        expected = ", ".join(str(status) for status in expected_statuses)
        raise RuntimeError(
            f"knowledge-service returned HTTP {status_code} for {method} {url}; expected {expected}: {body[:500]}"
        )
    return json.loads(body) if body.strip() else {}


def _success_statuses(request_spec: dict[str, object]) -> list[int]:
    return [int(status) for status in list(request_spec.get("success_statuses") or [])]


def _embedding_model(chunk: dict[str, Any]) -> str:
    metadata = dict(chunk.get("metadata") or {})
    return _text(
        metadata.get("embedding_model")
        or os.getenv("EMBEDDING_MODEL")
        or os.getenv("LOCAL_EMBEDDING_MODEL")
        or os.getenv("GOOGLE_EMBEDDING_MODEL")
        or os.getenv("OPENAI_EMBEDDING_MODEL")
    )


def _base_url(value: str | None) -> str:
    configured = _text(value or os.getenv("KNOWLEDGE_SERVICE_URL") or DEFAULT_KNOWLEDGE_SERVICE_URL)
    return configured.rstrip("/") or DEFAULT_KNOWLEDGE_SERVICE_URL


def _source_owner_id(source_id: str) -> str:
    normalized = _text(source_id)
    if "://" in normalized:
        return ""
    separator = normalized.find(":")
    if separator <= 0:
        return ""
    return normalized[:separator].strip()


def _truthy(value: str) -> bool:
    return value.strip().lower() in {"1", "true", "yes", "on"}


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


def _text(value: Any) -> str:
    return str(value or "").strip()


def main() -> None:
    parser = argparse.ArgumentParser(description="Rebuild PGVector rows for Java knowledge-service kb_chunk backlog.")
    parser.add_argument("--knowledge-service-url", default=None)
    parser.add_argument("--notebook-id", default="")
    parser.add_argument("--limit", type=int, default=100)
    parser.add_argument("--timeout-seconds", type=float, default=5.0)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    summary = rebuild_pending_embeddings(
        knowledge_service_url=args.knowledge_service_url,
        notebook_id=args.notebook_id,
        limit=args.limit,
        timeout_seconds=args.timeout_seconds,
        dry_run=args.dry_run,
    )
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    main()
