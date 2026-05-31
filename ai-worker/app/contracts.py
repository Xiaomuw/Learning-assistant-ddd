from __future__ import annotations

from enum import StrEnum
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator

from .generated_contracts import AI_TASK_RESULT_STATUSES, AI_TASK_TYPES, SOURCE_POLICIES


class AiTaskType(StrEnum):
    QA = AI_TASK_TYPES["QA"]
    PRACTICE_GENERATION = AI_TASK_TYPES["PRACTICE_GENERATION"]
    MASTERY_EVALUATION = AI_TASK_TYPES["MASTERY_EVALUATION"]


class SourcePolicy(StrEnum):
    NOTEBOOK_ONLY = SOURCE_POLICIES["NOTEBOOK_ONLY"]
    NOTEBOOK_PLUS_EXTERNAL = SOURCE_POLICIES["NOTEBOOK_PLUS_EXTERNAL"]
    OPEN_TOOLS = SOURCE_POLICIES["OPEN_TOOLS"]


class AiTaskResultStatus(StrEnum):
    COMPLETED = AI_TASK_RESULT_STATUSES["COMPLETED"]
    FAILED = AI_TASK_RESULT_STATUSES["FAILED"]


class _ExtensibleContractModel(BaseModel):
    model_config = ConfigDict(populate_by_name=True, extra="allow")

    def __getitem__(self, key: str) -> Any:
        if key in self.__class__.model_fields:
            return getattr(self, key)
        return (self.model_extra or {})[key]

    def get(self, key: str, default: Any = None) -> Any:
        if key in self.__class__.model_fields:
            value = getattr(self, key)
            return default if value is None else value
        return (self.model_extra or {}).get(key, default)


class AiQuizOption(_ExtensibleContractModel):
    key: Literal["A", "B", "C", "D"]
    text: str


class AiQuizItem(_ExtensibleContractModel):
    question: str
    options: list[AiQuizOption]
    correct_option: Literal["A", "B", "C", "D"]
    difficulty: str | None = None
    explanation: str | None = None
    option_rationales: dict[str, str] | None = None
    knowledge_point: str | None = None
    source_type: str | None = None
    source_name: str | None = None
    source_year: int | None = None
    question_id: str | None = None
    hint: str | None = None
    subject_id: str | None = None
    notebook_id: str | None = None
    chapter_id: str | None = None
    topic_id: str | None = None
    concept_id: str | None = None
    concept_name: str | None = None
    concept_mapping_status: str | None = None
    source_session_id: str | None = None
    tags: list[str] | None = None


class AiTaskCommand(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    task_id: str = Field(min_length=1)
    request_id: str = Field(min_length=1)
    client_request_id: str | None = None
    user_id: str = Field(min_length=1)
    session_id: str = Field(min_length=1)
    notebook_id: str = Field(min_length=1)
    task_type: AiTaskType
    source_policy: SourcePolicy
    allow_web: bool = False
    question: str = Field(min_length=1)
    chat_model: str | None = None
    payload: dict[str, Any] = Field(default_factory=dict)
    deadline_ms: int = Field(ge=1000)
    trace_context: dict[str, Any] = Field(default_factory=dict)

    @field_validator("task_id", "request_id", "user_id", "session_id", "notebook_id", "question", mode="before")
    @classmethod
    def _strip_required_nonblank_string(cls, value: Any) -> Any:
        if isinstance(value, str):
            normalized = value.strip()
            if not normalized:
                raise ValueError("must be non-blank")
            return normalized
        return value

    @field_validator("client_request_id", "chat_model", mode="before")
    @classmethod
    def _strip_optional_string(cls, value: Any) -> Any:
        if isinstance(value, str):
            normalized = value.strip()
            return normalized or None
        return value


class AiTaskResult(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    task_id: str = Field(min_length=1)
    status: AiTaskResultStatus
    final_response: dict[str, Any] = Field(default_factory=dict)
    quiz_items: list[AiQuizItem] = Field(default_factory=list)
    learning_events: list[dict[str, Any]] = Field(default_factory=list)
    tool_invocation_trace: dict[str, Any] = Field(default_factory=dict)
    evidence_refs: list[str] = Field(default_factory=list)
    external_evidence_judgement: dict[str, Any] = Field(default_factory=dict)
    error: dict[str, Any] | None = None
    metrics: dict[str, Any] = Field(default_factory=dict)

    @field_validator("task_id", mode="before")
    @classmethod
    def _strip_required_nonblank_string(cls, value: Any) -> Any:
        if isinstance(value, str):
            normalized = value.strip()
            if not normalized:
                raise ValueError("must be non-blank")
            return normalized
        return value

    @classmethod
    def failed(cls, command: AiTaskCommand, reason: str, message: str) -> "AiTaskResult":
        return cls(
            task_id=command.task_id,
            status=AiTaskResultStatus.FAILED,
            error={
                "code": reason,
                "reason": reason,
                "error": message,
                "retryable": reason in {"timeout", "model_unavailable", "workflow_error"},
                "request_id": command.request_id,
            },
            metrics={"request_id": command.request_id},
        )
