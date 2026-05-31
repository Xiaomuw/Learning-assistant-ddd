from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Callable
from uuid import uuid4

from app.application.errors import ValidationError
from app.orchestration.graphs.mastery.graph import build_graph
from app.persistence.repositories.graph_facts import (
    CompositeAttemptRepository,
    CompositeMasterySnapshotRepository,
    build_graph_fact_repositories,
    is_graph_facts_enabled,
)
from app.persistence.repositories.mastery import LegacyKnowledgeStatsMasteryRepository, LegacyPracticeAttemptRepository


@dataclass(frozen=True)
class MasteryReevaluationResult:
    user_id: str
    subject_id: str | None
    run_id: str
    updated_count: int
    snapshot_count: int
    consumed_signal_count: int
    warning_count: int


GraphFactory = Callable[..., Any]


def trigger_mastery_re_evaluation(
    *,
    user_id: str,
    subject_id: str | None = None,
    graph_factory: GraphFactory | None = None,
) -> MasteryReevaluationResult:
    normalized_user_id = _required_text(user_id, field_name="user_id")
    normalized_subject_id = _optional_text(subject_id)
    run_id = f"admin-mastery:{uuid4().hex}"
    graph = (graph_factory or build_mastery_re_evaluation_graph)(subject_id=normalized_subject_id)
    output = graph.compile().invoke(
        {
            "run_id": run_id,
            "user_id": normalized_user_id,
            "notebook_id": normalized_subject_id or "general",
            "graph_type": "mastery",
            "request_mode": "admin_re_evaluate",
            "source_policy": "admin",
            "user_message": "Admin-triggered mastery re-evaluation",
        }
    )

    warnings = _extract_warning_count(output)
    return MasteryReevaluationResult(
        user_id=normalized_user_id,
        subject_id=normalized_subject_id,
        run_id=run_id,
        updated_count=len(list(output.get("mastery_updates") or [])),
        snapshot_count=len([item for item in list(output.get("mastery_snapshot_ids") or []) if str(item or "").strip()]),
        consumed_signal_count=len(set(str(item) for item in list(output.get("consumed_signal_ids") or []) if str(item).strip())),
        warning_count=warnings,
    )


def build_mastery_re_evaluation_graph(*, subject_id: str | None = None) -> Any:
    normalized_subject_id = _optional_text(subject_id)
    legacy_attempts = LegacyPracticeAttemptRepository(subject_id=normalized_subject_id)
    legacy_snapshots = LegacyKnowledgeStatsMasteryRepository(subject_id=normalized_subject_id)
    if not is_graph_facts_enabled():
        return build_graph(
            attempt_repository=legacy_attempts,
            mastery_repository=legacy_snapshots,
        )

    repos = build_graph_fact_repositories()
    return build_graph(
        learning_event_repository=_SubjectFilteredLearningEventRepository(repos.learning_events, normalized_subject_id),
        attempt_repository=CompositeAttemptRepository(
            primary=_SubjectFilteredAttemptRepository(repos.attempts, normalized_subject_id),
            legacy=legacy_attempts,
        ),
        mastery_repository=CompositeMasterySnapshotRepository(
            primary=_SubjectFilteredMasterySnapshotRepository(repos.mastery_snapshots, normalized_subject_id),
            legacy=legacy_snapshots,
        ),
    )


@dataclass(frozen=True)
class _SubjectFilteredLearningEventRepository:
    base: Any
    subject_id: str | None

    def append(self, event: Any) -> str:
        return self.base.append(event)

    def list_for_user(self, *, user_id: str, limit: int = 100) -> list[Any]:
        events = list(self.base.list_for_user(user_id=user_id, limit=limit if self.subject_id is None else 500))
        if self.subject_id is None:
            return events[:limit]
        return [event for event in events if _event_subject_id(event) == self.subject_id][:limit]


@dataclass(frozen=True)
class _SubjectFilteredAttemptRepository:
    base: Any
    subject_id: str | None

    def create_attempt(self, payload: dict[str, Any]) -> str:
        return self.base.create_attempt(payload)

    def list_recent_attempts(self, *, user_id: str, limit: int = 100) -> list[dict[str, Any]]:
        attempts = list(self.base.list_recent_attempts(user_id=user_id, limit=limit if self.subject_id is None else 500))
        if self.subject_id is None:
            return attempts[:limit]
        return [attempt for attempt in attempts if str(attempt.get("subject_id") or "").strip() == self.subject_id][:limit]


@dataclass(frozen=True)
class _SubjectFilteredMasterySnapshotRepository:
    base: Any
    subject_id: str | None

    def upsert_snapshot(self, payload: dict[str, Any]) -> str:
        return self.base.upsert_snapshot(payload)

    def list_snapshots(self, *, user_id: str, limit: int = 100) -> list[dict[str, Any]]:
        snapshots = list(self.base.list_snapshots(user_id=user_id, limit=limit if self.subject_id is None else 500))
        if self.subject_id is None:
            return snapshots[:limit]
        return [snapshot for snapshot in snapshots if str(snapshot.get("subject_id") or "").strip() == self.subject_id][:limit]


def _event_subject_id(event: Any) -> str:
    payload = getattr(event, "payload", None)
    if isinstance(payload, dict):
        return str(payload.get("subject_id") or "").strip()
    return ""


def _extract_warning_count(output: dict[str, Any]) -> int:
    errors = list(output.get("errors") or [])
    final_response = output.get("final_response")
    if isinstance(final_response, dict):
        ui_payload = final_response.get("ui_payload")
        if isinstance(ui_payload, dict):
            errors.extend(list(ui_payload.get("errors") or []))
    return len(errors)


def _required_text(value: str, *, field_name: str) -> str:
    text = str(value or "").strip()
    if not text:
        raise ValidationError(f"{field_name} 不能为空")
    return text


def _optional_text(value: str | None) -> str | None:
    text = str(value or "").strip()
    return text or None

