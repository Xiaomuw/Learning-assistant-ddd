from __future__ import annotations

import importlib
import json
import os
import unittest
import sys
from pathlib import Path
from unittest.mock import patch

from pydantic import ValidationError

AI_WORKER_ROOT = Path(__file__).resolve().parents[1]
if str(AI_WORKER_ROOT) not in sys.path:
    sys.path.insert(0, str(AI_WORKER_ROOT))

from app.contracts import AiQuizItem, AiTaskCommand, AiTaskResult, AiTaskResultStatus, AiTaskType, SourcePolicy
from app import backend_bridge
from app import knowledge_rebuild
from app import runtime
from app import vector_search
from app.generated_contracts import (
    AI_TASK_CHANNELS,
    AI_TASK_RESULT_STATUSES,
    AI_TASK_TYPES,
    AI_WORKER_HEALTH_STATUSES,
    CHAT_RESPONSE_QUESTION_TYPES,
    CHAT_RESPONSE_ROUTES,
    EMBEDDING_CHUNK_STATUSES,
    AiWorkerHealth,
    EmbeddingBacklog,
    EmbeddingChunk,
    EmbeddingReadyRequest,
    EvidenceChunk,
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
    RetrievalContext,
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


class AiWorkerContractTest(unittest.TestCase):
    def test_command_accepts_required_envelope(self) -> None:
        command = AiTaskCommand.model_validate(
            {
                "task_id": "job-1",
                "request_id": "req-1",
                "client_request_id": "client-1",
                "user_id": "u1",
                "session_id": "s1",
                "notebook_id": "data-structure",
                "task_type": "qa",
                "source_policy": "open_tools",
                "allow_web": True,
                "question": "HTTP 最新版本是什么？",
                "chat_model": "deepseek-v4-pro",
                "payload": {"subject_id": "data-structure"},
                "deadline_ms": 5000,
                "trace_context": {"request_id": "req-1"},
            }
        )

        self.assertEqual(command.task_id, "job-1")
        self.assertTrue(command.allow_web)
        self.assertEqual(command.chat_model, "deepseek-v4-pro")

    def test_command_trims_optional_and_required_string_fields(self) -> None:
        command = AiTaskCommand.model_validate(
            {
                "task_id": " job-1 ",
                "request_id": " req-1 ",
                "client_request_id": " client-1 ",
                "user_id": " u1 ",
                "session_id": " s1 ",
                "notebook_id": " data-structure ",
                "task_type": "qa",
                "source_policy": "open_tools",
                "allow_web": False,
                "question": " 解释 HTTP ",
                "chat_model": " deepseek-v4-pro ",
                "payload": {},
                "deadline_ms": 5000,
                "trace_context": {},
            }
        )

        self.assertEqual(command.task_id, "job-1")
        self.assertEqual(command.request_id, "req-1")
        self.assertEqual(command.client_request_id, "client-1")
        self.assertEqual(command.user_id, "u1")
        self.assertEqual(command.session_id, "s1")
        self.assertEqual(command.notebook_id, "data-structure")
        self.assertEqual(command.question, "解释 HTTP")
        self.assertEqual(command.chat_model, "deepseek-v4-pro")

    def test_command_rejects_blank_required_string_fields(self) -> None:
        base = _command().model_dump(mode="json")

        for field in ("task_id", "request_id", "user_id", "session_id", "notebook_id", "question"):
            payload = dict(base)
            payload[field] = "   "
            with self.subTest(field=field):
                with self.assertRaisesRegex(ValidationError, field):
                    AiTaskCommand.model_validate(payload)

    def test_failed_result_keeps_retry_policy(self) -> None:
        command = _command()

        result = AiTaskResult.failed(command, "workflow_error", "boom")

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["request_id"], "req-1")
        self.assertTrue(result.error["retryable"])

    def test_result_rejects_blank_task_id(self) -> None:
        with self.assertRaisesRegex(ValidationError, "task_id"):
            AiTaskResult(
                task_id="   ",
                status=AiTaskResultStatus.COMPLETED,
                final_response={},
                quiz_items=[],
                learning_events=[],
                tool_invocation_trace={},
                evidence_refs=[],
                external_evidence_judgement={},
                metrics={},
            )

    def test_result_rejects_non_contract_status(self) -> None:
        with self.assertRaises(ValidationError):
            AiTaskResult(
                task_id="job-1",
                status="pending",
                final_response={},
                quiz_items=[],
                learning_events=[],
                tool_invocation_trace={},
                evidence_refs=[],
                external_evidence_judgement={},
                metrics={},
            )

    def test_result_parses_quiz_items_as_extensible_contract_models(self) -> None:
        result = AiTaskResult(
            task_id="job-1",
            status=AiTaskResultStatus.COMPLETED,
            quiz_items=[
                {
                    "question": "栈的访问规则是什么？",
                    "options": [
                        {"key": "A", "text": "先进先出", "legacy_weight": 1},
                        {"key": "B", "text": "后进先出"},
                        {"key": "C", "text": "随机访问"},
                        {"key": "D", "text": "按优先级"},
                    ],
                    "correct_option": "B",
                    "question_id": "q1",
                    "adaptive_score": 0.82,
                }
            ],
        )

        self.assertIsInstance(result.quiz_items[0], AiQuizItem)
        self.assertEqual(result.quiz_items[0]["question_id"], "q1")
        self.assertEqual(result.quiz_items[0]["adaptive_score"], 0.82)
        self.assertEqual(result.quiz_items[0]["options"][0]["legacy_weight"], 1)
        self.assertEqual(
            result.model_dump(mode="json")["quiz_items"][0]["adaptive_score"],
            0.82,
        )

    def test_result_rejects_non_contract_quiz_option_key(self) -> None:
        with self.assertRaisesRegex(ValidationError, "quiz_items.0.options.0.key"):
            AiTaskResult(
                task_id="job-1",
                status=AiTaskResultStatus.COMPLETED,
                quiz_items=[
                    {
                        "question": "栈的访问规则是什么？",
                        "options": [
                            {"key": "AA", "text": "先进先出"},
                            {"key": "B", "text": "后进先出"},
                            {"key": "C", "text": "随机访问"},
                            {"key": "D", "text": "按优先级"},
                        ],
                        "correct_option": "B",
                    }
                ],
            )

    def test_worker_discards_completed_result_after_task_deadline(self) -> None:
        command = _command(deadline_ms=1000)
        completed = AiTaskResult(
            task_id=command.task_id,
            status=AiTaskResultStatus.COMPLETED,
            final_response={"final_answer": "late answer"},
            metrics={"runtime": "fake_runtime"},
        )

        with (
            patch.object(runtime, "_run_existing_python_qa", return_value=completed),
            patch.object(runtime.time, "perf_counter", side_effect=[0.0, 2.25]),
        ):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "timeout")
        self.assertEqual(result.error["request_id"], command.request_id)
        self.assertTrue(result.error["retryable"])
        self.assertEqual(result.metrics["latency_ms"], 2250)
        self.assertEqual(result.metrics["deadline_ms"], 1000)
        self.assertEqual(result.metrics["policy_guard"], "ai_task_deadline_exceeded")
        self.assertEqual(result.metrics["discarded_status"], "completed")

    def test_worker_discards_runtime_result_with_different_task_id(self) -> None:
        command = _command()
        mismatched = AiTaskResult(
            task_id="other-job",
            status=AiTaskResultStatus.COMPLETED,
            final_response={"final_answer": "wrong job"},
            metrics={"runtime": "fake_runtime"},
        )

        with patch.object(runtime, "_run_existing_python_qa", return_value=mismatched):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.task_id, command.task_id)
        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "ai_task_result_task_id_mismatch")
        self.assertEqual(result.error["request_id"], command.request_id)
        self.assertFalse(result.error["retryable"])
        self.assertEqual(result.error["expected_task_id"], command.task_id)
        self.assertEqual(result.error["actual_task_id"], "other-job")
        self.assertEqual(result.metrics["policy_guard"], "ai_task_result_task_id_mismatch")
        self.assertEqual(result.metrics["discarded_status"], "completed")
        self.assertEqual(result.metrics["expected_task_id"], command.task_id)
        self.assertEqual(result.metrics["actual_task_id"], "other-job")

    def test_worker_enums_use_generated_asyncapi_constants(self) -> None:
        self.assertEqual(AiTaskType.QA.value, AI_TASK_TYPES["QA"])
        self.assertEqual(AiTaskType.PRACTICE_GENERATION.value, AI_TASK_TYPES["PRACTICE_GENERATION"])
        self.assertEqual(SourcePolicy.NOTEBOOK_ONLY.value, SOURCE_POLICIES["NOTEBOOK_ONLY"])
        self.assertEqual(SourcePolicy.OPEN_TOOLS.value, SOURCE_POLICIES["OPEN_TOOLS"])
        self.assertEqual(AiTaskResultStatus.COMPLETED.value, AI_TASK_RESULT_STATUSES["COMPLETED"])
        self.assertEqual(AiTaskResultStatus.FAILED.value, AI_TASK_RESULT_STATUSES["FAILED"])

    def test_ai_worker_app_does_not_import_business_write_boundaries(self) -> None:
        forbidden_markers = (
            "app.persistence.",
            "app.infrastructure.db",
            "build_graph_fact_repositories",
            "build_production_graph",
            "SessionLocal",
            "create_engine(",
            ".commit(",
            ".flush(",
            "psycopg",
            "sqlalchemy",
        )
        violations: list[str] = []
        for path in sorted((AI_WORKER_ROOT / "app").rglob("*.py")):
            text = path.read_text(encoding="utf-8")
            for marker in forbidden_markers:
                if marker in text:
                    violations.append(f"{path.relative_to(AI_WORKER_ROOT)} imports or calls {marker}")

        self.assertEqual(violations, [])

    def test_notebook_only_forces_web_disabled_when_calling_existing_runtime(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)
        calls: list[dict[str, object]] = []

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            calls.append({"allow_web": allow_web, "chat_model": _command.chat_model})
            return _execution("根据 notebook 回答。"), {
                "source_policy": "notebook_only",
                "evidence": [{"id": "nb-1", "source_type": "notebook", "text": "HTTP 是应用层协议。"}],
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(calls, [{"allow_web": False, "chat_model": "deepseek-v4-pro"}])
        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["nb-1"])
        self.assertFalse(result.metrics["effective_allow_web"])
        self.assertEqual(result.metrics["source_policy"], "notebook_only")
        self.assertEqual(result.metrics["chat_model"], "deepseek-v4-pro")

    def test_qa_runtime_passes_capped_answer_repair_budget_to_existing_runtime(self) -> None:
        command = _command(payload={"max_answer_repair_attempts": 99})
        calls: list[dict[str, object]] = []

        def fake_run_chat_once_with_state(**kwargs):
            calls.append(kwargs)
            return _execution("根据 notebook 回答。"), {
                "evidence": [{"id": "nb-1", "source_type": "notebook", "text": "HTTP 是应用层协议。"}],
            }

        with (
            patch.object(runtime, "_ensure_backend_on_path"),
            patch.dict(
                sys.modules,
                {
                    "app.application": _module(package=True),
                    "app.application.chat": _module(package=True),
                    "app.application.chat.service": _module(run_chat_once_with_state=fake_run_chat_once_with_state),
                },
            ),
        ):
            runtime._invoke_existing_chat_runtime(command, allow_web=True)

        self.assertEqual(calls[0]["max_repair_count"], runtime.MAX_ANSWER_REPAIR_ATTEMPTS)
        self.assertFalse(calls[0]["persist"])
        self.assertEqual(calls[0]["model_name"], "deepseek-v4-pro")

    def test_worker_rejects_answer_repair_attempts_above_cap(self) -> None:
        command = _command(source_policy="open_tools", allow_web=False)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("修复后回答。"), {
                "source_policy": "open_tools",
                "evidence": [{"id": "nb-1", "source_type": "notebook", "text": "HTTP 是应用层协议。"}],
                "answer_repair_attempt_count": runtime.MAX_ANSWER_REPAIR_ATTEMPTS + 1,
                "repair_count": runtime.MAX_ANSWER_REPAIR_ATTEMPTS + 1,
                "max_repair_count": runtime.MAX_ANSWER_REPAIR_ATTEMPTS,
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "answer_repair_retry_limit_exceeded")
        self.assertEqual(result.metrics["policy_guard"], "answer_repair_retry_cap")
        self.assertEqual(result.metrics["answer_repair_attempt_count"], runtime.MAX_ANSWER_REPAIR_ATTEMPTS + 1)
        self.assertEqual(result.metrics["max_answer_repair_attempts"], runtime.MAX_ANSWER_REPAIR_ATTEMPTS)

    def test_notebook_only_rejects_runtime_result_that_attempted_web_search(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("联网结果。"), {
                "source_policy": "notebook_only",
                "evidence": [{"id": "web-1", "source_type": "web", "text": "外部内容"}],
                "web_search_attempted": True,
                "web_search_used": True,
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "web_search"}],
                    "didUseWebSearch": True,
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "source_policy_violation")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_rejects_web_evidence_even_without_web_trace(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("被外部证据污染的回答。"), {
                "source_policy": "notebook_only",
                "evidence": [
                    {
                        "id": "web-1",
                        "source_type": "web",
                        "source_id": "https://example.test/http3",
                        "text": "外部内容",
                    }
                ],
                "web_search_attempted": False,
                "web_search_used": False,
                "external_evidence_gate": {"sufficient": True, "usable_evidence_refs": ["web-1"]},
                "external_evidence_judgement": {"status": "strong", "verified_count": 1},
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "source_policy_violation")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_rejects_external_evidence_even_without_web_trace(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("被外部证据污染的回答。"), {
                "source_policy": "notebook_only",
                "evidence": [
                    {
                        "id": "external-1",
                        "source_type": "external",
                        "source_id": "https://example.test/http3",
                        "text": "外部内容",
                    }
                ],
                "web_search_attempted": False,
                "web_search_used": False,
                "external_evidence_gate": {"sufficient": True, "usable_evidence_refs": ["external-1"]},
                "external_evidence_judgement": {"status": "strong", "verified_count": 1},
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "source_policy_violation")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_allows_internal_search_tool_trace_with_notebook_evidence(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=False)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("根据 notebook 内部检索结果回答。"), {
                "source_policy": "notebook_only",
                "evidence": [
                    {
                        "id": "nb-1",
                        "source_type": "notebook",
                        "source_id": "doc-1",
                        "text": "HTTP 是应用层协议。",
                    }
                ],
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "vector_search", "provider": "knowledge-service"}],
                    "didUseWebSearch": False,
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["nb-1"])
        self.assertEqual(result.metrics["source_policy"], "notebook_only")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_preserves_uploaded_url_evidence(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("根据上传 URL 资料回答。"), {
                "source_policy": "notebook_only",
                "evidence": [
                    {
                        "id": "url-1",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "用户上传 URL 中的内部资料。",
                    }
                ],
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["url-1"])
        self.assertEqual(result.metrics["source_policy"], "notebook_only")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_without_evidence_returns_insufficient_evidence_result(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=False)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("通用知识回答。"), {
                "source_policy": "notebook_only",
                "evidence": [],
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {},
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.final_response["ui_payload"]["answer_mode"], "insufficient_notebook")
        self.assertEqual(result.learning_events[0]["event_type"], "insufficient_evidence")
        self.assertEqual(result.metrics["policy_guard"], "notebook_only_insufficient_evidence")

    def test_notebook_only_with_empty_prefetched_evidence_bypasses_runtime(self) -> None:
        command = _command(
            source_policy="notebook_only",
            allow_web=True,
            payload={
                "retrieval_context": {"notebook_id": "empty-notebook", "chunks": [], "metadata": {}},
                "internal_evidence": [],
                "internal_evidence_count": 0,
            },
        )

        with patch.object(runtime, "_invoke_existing_chat_runtime") as invoke_runtime:
            result = runtime.dispatch_task(command)

        invoke_runtime.assert_not_called()
        self.assertEqual(result.status, "completed")
        self.assertEqual(result.final_response["source_usage"], "notebook_only")
        self.assertEqual(result.final_response["ui_payload"]["answer_mode"], "insufficient_notebook")
        self.assertFalse(result.final_response["web_search_attempted"])
        self.assertEqual(result.metrics["runtime"], "prefetched_evidence_gate")
        self.assertFalse(result.metrics["effective_allow_web"])
        self.assertEqual(result.metrics["policy_guard"], "notebook_only_insufficient_evidence")

    def test_open_tools_with_empty_prefetched_evidence_and_allow_web_calls_runtime(self) -> None:
        command = _command(
            source_policy="open_tools",
            allow_web=True,
            payload={
                "retrieval_context": {"notebook_id": "empty-notebook", "chunks": [], "metadata": {}},
                "internal_evidence": [],
                "internal_evidence_count": 0,
            },
        )
        calls: list[bool] = []

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            calls.append(allow_web)
            return _execution("根据通过 judge 的外部证据回答。"), {
                "source_policy": "open_tools",
                "evidence": [
                    {
                        "id": "web-1",
                        "source_type": "web",
                        "source_id": "https://example.test/http3",
                        "text": "HTTP/3 浏览器支持资料。",
                    }
                ],
                "web_search_attempted": True,
                "web_search_used": True,
                "external_evidence_gate": {"sufficient": True, "usable_evidence_refs": ["web-1"]},
                "external_evidence_judgement": {"status": "strong", "verified_count": 1},
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "web_search"}],
                    "didUseWebSearch": True,
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(calls, [True])
        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["web-1"])
        self.assertEqual(result.external_evidence_judgement["status"], "strong")
        self.assertEqual(result.metrics["runtime"], "existing_python_qagraph")
        self.assertTrue(result.metrics["effective_allow_web"])
        self.assertEqual(result.metrics["source_policy"], "open_tools")

    def test_web_answer_evidence_requires_external_judge_before_worker_result(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("联网证据回答。"), {
                "source_policy": "open_tools",
                "evidence": [
                    {
                        "id": "web-1",
                        "source_type": "web",
                        "source_id": "https://example.test/http3",
                        "text": "HTTP/3 浏览器支持资料。",
                        "score": 0.92,
                    }
                ],
                "web_search_attempted": True,
                "web_search_used": True,
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "web_search"}],
                    "didUseWebSearch": True,
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "external_evidence_policy_violation")
        self.assertTrue(result.metrics["effective_allow_web"])
        self.assertEqual(result.metrics["policy_guard"], "external_evidence_requires_judge")

    def test_external_judge_string_false_does_not_accept_web_evidence(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("联网证据回答。"), {
                "source_policy": "open_tools",
                "evidence": [
                    {
                        "id": "web-1",
                        "source_type": "web",
                        "source_id": "https://example.test/http3",
                        "text": "HTTP/3 浏览器支持资料。",
                    }
                ],
                "web_search_attempted": "true",
                "web_search_used": "true",
                "external_evidence_gate": {"sufficient": "false", "usable_evidence_refs": ["web-1"]},
                "external_evidence_judgement": {"accepted": "false", "sufficient": "false"},
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "web_search"}],
                    "didUseWebSearch": "true",
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "external_evidence_policy_violation")
        self.assertEqual(result.metrics["policy_guard"], "external_evidence_requires_judge")

    def test_external_answer_evidence_requires_external_judge_before_worker_result(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("外部证据回答。"), {
                "source_policy": "open_tools",
                "evidence": [
                    {
                        "id": "external-1",
                        "source_type": "external",
                        "source_id": "https://example.test/http3",
                        "text": "HTTP/3 浏览器支持资料。",
                        "score": 0.92,
                    }
                ],
                "web_search_attempted": True,
                "web_search_used": True,
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "browser_search"}],
                    "didUseWebSearch": True,
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "external_evidence_policy_violation")
        self.assertTrue(result.metrics["effective_allow_web"])
        self.assertEqual(result.metrics["policy_guard"], "external_evidence_requires_judge")

    def test_url_evidence_ref_requires_external_judge_before_worker_result(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)
        raw_result = AiTaskResult(
            task_id=command.task_id,
            status=AiTaskResultStatus.COMPLETED,
            final_response={
                "final_answer": "HTTP/3 已获得主流浏览器支持。",
                "source_usage": "open_tools",
            },
            quiz_items=[],
            learning_events=[],
            tool_invocation_trace={"toolCallCount": 0, "didUseWebSearch": False},
            evidence_refs=["https://example.test/http3"],
            external_evidence_judgement={},
            metrics={"request_id": command.request_id},
        )

        result = runtime._enforce_worker_policy(command, raw_result, {})

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "external_evidence_policy_violation")
        self.assertEqual(result.metrics["policy_guard"], "external_evidence_requires_judge")

    def test_final_response_web_evidence_requires_external_judge_before_worker_result(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("联网证据回答。"), {
                "source_policy": "open_tools",
                "final_response": {
                    "evidence": [
                        {
                            "id": "web-final-1",
                            "source_type": "web",
                            "source_id": "https://example.test/http3",
                            "text": "HTTP/3 浏览器支持资料。",
                        }
                    ]
                },
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "external_evidence_policy_violation")
        self.assertEqual(result.metrics["policy_guard"], "external_evidence_requires_judge")

    def test_web_answer_evidence_with_external_judge_is_preserved(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("联网证据回答。"), {
                "source_policy": "open_tools",
                "evidence": [
                    {
                        "id": "web-1",
                        "source_type": "web",
                        "source_id": "https://example.test/http3",
                        "text": "HTTP/3 浏览器支持资料。",
                        "score": 0.92,
                    }
                ],
                "web_search_attempted": True,
                "web_search_used": True,
                "external_evidence_gate": {"sufficient": True, "usable_evidence_refs": ["web-1"]},
                "external_evidence_judgement": {"status": "strong", "verified_count": 1},
                "tool_invocation_trace": {
                    "toolCallCount": 1,
                    "toolCalls": [{"name": "web_search"}],
                    "didUseWebSearch": True,
                    "didUseAnyTool": True,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["web-1"])
        self.assertEqual(result.external_evidence_judgement["status"], "strong")
        self.assertTrue(result.metrics["effective_allow_web"])

    def test_notebook_only_rejects_final_response_web_evidence_without_web_trace(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("被 final_response 外部证据污染的回答。"), {
                "source_policy": "notebook_only",
                "final_response": {
                    "answer_evidence": [
                        {
                            "id": "web-final-1",
                            "source_type": "web",
                            "source_id": "https://example.test/http3",
                            "text": "外部内容",
                        }
                    ]
                },
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "source_policy_violation")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_rejects_url_evidence_ref_without_web_trace(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)
        raw_result = AiTaskResult(
            task_id=command.task_id,
            status=AiTaskResultStatus.COMPLETED,
            final_response={
                "final_answer": "HTTP/3 已获得主流浏览器支持。",
                "source_usage": "notebook_only",
            },
            quiz_items=[],
            learning_events=[],
            tool_invocation_trace={"toolCallCount": 0, "didUseWebSearch": False},
            evidence_refs=["https://example.test/http3"],
            external_evidence_judgement={"status": "strong", "accepted": True},
            metrics={"request_id": command.request_id},
        )

        result = runtime._enforce_worker_policy(command, raw_result, {})

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["code"], "source_policy_violation")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_preserves_internal_evidence_ref_with_web_topic_prefix(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)
        raw_result = AiTaskResult(
            task_id=command.task_id,
            status=AiTaskResultStatus.COMPLETED,
            final_response={
                "final_answer": "WebSocket 资料来自 notebook chunk。",
                "source_usage": "notebook_only",
            },
            quiz_items=[],
            learning_events=[],
            tool_invocation_trace={"toolCallCount": 0, "didUseWebSearch": False},
            evidence_refs=["web-development-chunk-1"],
            external_evidence_judgement={},
            metrics={"request_id": command.request_id},
        )

        result = runtime._enforce_worker_policy(command, raw_result, {})

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["web-development-chunk-1"])
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_web_source_usage_with_judged_dash_style_evidence_ref_is_preserved(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)
        raw_result = AiTaskResult(
            task_id=command.task_id,
            status=AiTaskResultStatus.COMPLETED,
            final_response={
                "final_answer": "HTTP/3 已获得主流浏览器支持。",
                "source_usage": "web",
                "web_search_used": True,
            },
            quiz_items=[],
            learning_events=[],
            tool_invocation_trace={"toolCallCount": 1, "didUseWebSearch": True},
            evidence_refs=["web-http3"],
            external_evidence_judgement={"status": "strong", "usable_evidence_refs": ["web-http3"]},
            metrics={"request_id": command.request_id},
        )

        result = runtime._enforce_worker_policy(command, raw_result, {})

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["web-http3"])
        self.assertTrue(result.metrics["effective_allow_web"])

    def test_mixed_answer_judge_usable_refs_only_constrain_external_refs(self) -> None:
        command = _command(source_policy="open_tools", allow_web=True)
        raw_result = AiTaskResult(
            task_id=command.task_id,
            status=AiTaskResultStatus.COMPLETED,
            final_response={
                "final_answer": "结合 notebook 和联网证据回答。",
                "source_usage": "mixed",
                "web_search_used": True,
            },
            quiz_items=[],
            learning_events=[],
            tool_invocation_trace={"toolCallCount": 1, "didUseWebSearch": True},
            evidence_refs=["nb-1", "web-http3"],
            external_evidence_judgement={"status": "strong", "usable_evidence_refs": ["web-http3"]},
            metrics={"request_id": command.request_id},
        )

        result = runtime._enforce_worker_policy(command, raw_result, {})

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["nb-1", "web-http3"])
        self.assertTrue(result.metrics["effective_allow_web"])

    def test_notebook_only_string_false_web_flags_do_not_trigger_policy_violation(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("根据 notebook 内部证据回答。"), {
                "source_policy": "notebook_only",
                "evidence": [
                    {
                        "id": "nb-1",
                        "source_type": "notebook",
                        "source_id": "doc-1",
                        "text": "HTTP 是应用层协议。",
                    }
                ],
                "web_search_attempted": "false",
                "web_search_used": "false",
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": "false",
                    "didUseAnyTool": "false",
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["nb-1"])
        self.assertFalse(result.final_response["web_search_attempted"])
        self.assertFalse(result.final_response["web_search_used"])
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_notebook_only_preserves_uploaded_url_final_response_evidence(self) -> None:
        command = _command(source_policy="notebook_only", allow_web=True)

        def fake_runtime(_command: AiTaskCommand, *, allow_web: bool):
            return _execution("根据上传 URL 资料回答。"), {
                "source_policy": "notebook_only",
                "final_response": {
                    "evidence_chunks": [
                        {
                            "id": "url-final-1",
                            "source_type": "url",
                            "source_id": "https://uploaded.example.test/lesson",
                            "text": "用户上传 URL 中的内部资料。",
                        }
                    ]
                },
                "web_search_attempted": False,
                "web_search_used": False,
                "tool_invocation_trace": {
                    "toolCallCount": 0,
                    "toolCalls": [],
                    "didUseWebSearch": False,
                    "didUseAnyTool": False,
                },
            }

        with patch.object(runtime, "_invoke_existing_chat_runtime", side_effect=fake_runtime):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.evidence_refs, ["url-final-1"])
        self.assertEqual(result.metrics["source_policy"], "notebook_only")
        self.assertFalse(result.metrics["effective_allow_web"])

    def test_prefetched_internal_evidence_is_normalized_for_qa_runtime(self) -> None:
        command = _command(
            payload={
                "internal_evidence": [
                    {
                        "id": "chunk-1",
                        "source_type": "notebook",
                        "source_id": "doc-1",
                        "text": "HTTP 是应用层协议。",
                        "score": 0.9,
                        "metadata": {"source": "knowledge-service"},
                    }
                ]
            }
        )

        evidence = runtime._prefetched_evidence(command)

        self.assertEqual(evidence[0]["id"], "chunk-1")
        self.assertEqual(evidence[0]["source_type"], "notebook")

    def test_backend_bridge_extends_worker_app_package_path(self) -> None:
        backend_root = backend_bridge.ensure_backend_on_path()

        import app as worker_app

        self.assertIsNotNone(backend_root)
        self.assertTrue(any(str(path).endswith("/backend/app") for path in list(worker_app.__path__)))

    def test_knowledge_rebuild_upserts_pgvector_rows_and_marks_chunks_ready(self) -> None:
        upsert_calls: list[dict[str, object]] = []
        ready_calls: list[dict[str, object]] = []

        class FakeEmbedding:
            def embed_documents(self, texts: list[str]) -> list[list[float]]:
                return [[float(index), 1.0] for index, _ in enumerate(texts)]

        def fake_resolve_collection_name(*, subject_id: str | None = None, user_id: str | None = None) -> str:
            return f"{subject_id}:{user_id or 'shared'}"

        def fake_upsert(collection_name: str, rows: list[dict]) -> int:
            upsert_calls.append({"collection_name": collection_name, "rows": rows})
            return len(rows)

        def fake_mark_ready(_base_url: str, **kwargs) -> dict:
            ready_calls.append(dict(kwargs))
            return {"id": kwargs["chunk_id"], "embedding_status": EMBEDDING_CHUNK_STATUSES["READY"]}

        with (
            patch.object(
                knowledge_rebuild,
                "_fetch_backlog",
                return_value=[
                    {
                        "id": "chunk-1",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "HTTP 是应用层协议。",
                        "metadata": {"user_id": "u1", "doc_type": "url"},
                    }
                ],
            ),
            patch.object(
                knowledge_rebuild,
                "_load_vector_runtime",
                return_value=(FakeEmbedding(), fake_resolve_collection_name, fake_upsert),
            ),
            patch.object(knowledge_rebuild, "_mark_ready", side_effect=fake_mark_ready),
        ):
            summary = knowledge_rebuild.rebuild_pending_embeddings(
                knowledge_service_url="http://knowledge-service:8102",
                limit=10,
            )

        self.assertEqual(summary["pending"], 1)
        self.assertEqual(summary["written"], 1)
        self.assertEqual(summary["marked_ready"], 1)
        self.assertEqual(upsert_calls[0]["collection_name"], "computer-network:u1")
        self.assertEqual(upsert_calls[0]["rows"][0]["custom_id"], "chunk-1")
        self.assertEqual(upsert_calls[0]["rows"][0]["metadata"]["rebuild_source"], "java_knowledge_service")
        self.assertEqual(
            upsert_calls[0]["rows"][0]["metadata"]["embedding_status"],
            EMBEDDING_CHUNK_STATUSES["PENDING"],
        )
        self.assertEqual(ready_calls[0]["vector_id"], "chunk-1")
        self.assertEqual(
            ready_calls[0]["metadata"]["embedding_status"],
            EMBEDDING_CHUNK_STATUSES["READY"],
        )

    def test_knowledge_rebuild_dry_run_does_not_load_vector_runtime(self) -> None:
        with (
            patch.object(knowledge_rebuild, "_fetch_backlog", return_value=[{"id": "chunk-1", "text": "HTTP"}]),
            patch.object(knowledge_rebuild, "_load_vector_runtime") as load_runtime,
        ):
            summary = knowledge_rebuild.rebuild_pending_embeddings(dry_run=True)

        self.assertEqual(summary["pending"], 1)
        self.assertTrue(summary["dry_run"])
        load_runtime.assert_not_called()

    def test_knowledge_rebuild_partial_pgvector_upsert_does_not_mark_chunks_ready(self) -> None:
        class FakeEmbedding:
            def embed_documents(self, texts: list[str]) -> list[list[float]]:
                return [[float(index), 1.0] for index, _ in enumerate(texts)]

        def fake_resolve_collection_name(*, subject_id: str | None = None, user_id: str | None = None) -> str:
            return f"{subject_id}:{user_id or 'shared'}"

        with (
            patch.object(
                knowledge_rebuild,
                "_fetch_backlog",
                return_value=[
                    {
                        "id": "chunk-1",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "HTTP 是应用层协议。",
                        "metadata": {"user_id": "u1"},
                    },
                    {
                        "id": "chunk-2",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "TCP 提供可靠传输。",
                        "metadata": {"user_id": "u1"},
                    },
                ],
            ),
            patch.object(
                knowledge_rebuild,
                "_load_vector_runtime",
                return_value=(FakeEmbedding(), fake_resolve_collection_name, lambda _collection, _rows: 1),
            ),
            patch.object(knowledge_rebuild, "_mark_ready") as mark_ready,
        ):
            summary = knowledge_rebuild.rebuild_pending_embeddings()

        self.assertEqual(summary["pending"], 2)
        self.assertEqual(summary["written"], 1)
        self.assertEqual(summary["marked_ready"], 0)
        self.assertEqual(summary["failed"], 2)
        self.assertIn("partial_pgvector_upsert", summary["errors"][0])
        mark_ready.assert_not_called()

    def test_knowledge_rebuild_embedding_count_mismatch_does_not_upsert_or_mark_ready(self) -> None:
        class FakeEmbedding:
            def embed_documents(self, _texts: list[str]) -> list[list[float]]:
                return [[1.0, 0.0]]

        def fake_resolve_collection_name(*, subject_id: str | None = None, user_id: str | None = None) -> str:
            return f"{subject_id}:{user_id or 'shared'}"

        upsert_calls: list[dict[str, object]] = []

        def fake_upsert(collection_name: str, rows: list[dict[str, object]]) -> int:
            upsert_calls.append({"collection_name": collection_name, "rows": rows})
            return len(rows)

        with (
            patch.object(
                knowledge_rebuild,
                "_fetch_backlog",
                return_value=[
                    {
                        "id": "chunk-1",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "HTTP 是应用层协议。",
                        "metadata": {"user_id": "u1"},
                    },
                    {
                        "id": "chunk-2",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "TCP 提供可靠传输。",
                        "metadata": {"user_id": "u1"},
                    },
                ],
            ),
            patch.object(
                knowledge_rebuild,
                "_load_vector_runtime",
                return_value=(FakeEmbedding(), fake_resolve_collection_name, fake_upsert),
            ),
            patch.object(knowledge_rebuild, "_mark_ready") as mark_ready,
        ):
            summary = knowledge_rebuild.rebuild_pending_embeddings()

        self.assertEqual(summary["pending"], 2)
        self.assertEqual(summary["written"], 0)
        self.assertEqual(summary["marked_ready"], 0)
        self.assertEqual(summary["failed"], 2)
        self.assertEqual(summary["collections"], {})
        self.assertIn("embedding_count_mismatch", summary["errors"][0])
        self.assertIn("got 1 for 2", summary["errors"][0])
        self.assertEqual(upsert_calls, [])
        mark_ready.assert_not_called()

    def test_knowledge_rebuild_partial_collection_failure_does_not_block_other_collections(self) -> None:
        ready_calls: list[dict[str, object]] = []

        class FakeEmbedding:
            def embed_documents(self, texts: list[str]) -> list[list[float]]:
                return [[float(index), 1.0] for index, _ in enumerate(texts)]

        def fake_resolve_collection_name(*, subject_id: str | None = None, user_id: str | None = None) -> str:
            return f"{subject_id}:{user_id or 'shared'}"

        def fake_upsert(collection_name: str, rows: list[dict[str, object]]) -> int:
            if collection_name == "computer-network:u1":
                return 0
            return len(rows)

        def fake_mark_ready(_base_url: str, **kwargs) -> dict:
            ready_calls.append(dict(kwargs))
            return {"id": kwargs["chunk_id"], "embedding_status": EMBEDDING_CHUNK_STATUSES["READY"]}

        with (
            patch.object(
                knowledge_rebuild,
                "_fetch_backlog",
                return_value=[
                    {
                        "id": "chunk-u1",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "HTTP 是应用层协议。",
                        "metadata": {"user_id": "u1"},
                    },
                    {
                        "id": "chunk-u2",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u2:source",
                        "text": "TCP 提供可靠传输。",
                        "metadata": {"user_id": "u2"},
                    },
                ],
            ),
            patch.object(
                knowledge_rebuild,
                "_load_vector_runtime",
                return_value=(FakeEmbedding(), fake_resolve_collection_name, fake_upsert),
            ),
            patch.object(knowledge_rebuild, "_mark_ready", side_effect=fake_mark_ready),
        ):
            summary = knowledge_rebuild.rebuild_pending_embeddings()

        self.assertEqual(summary["pending"], 2)
        self.assertEqual(summary["written"], 1)
        self.assertEqual(summary["marked_ready"], 1)
        self.assertEqual(summary["failed"], 1)
        self.assertEqual(summary["collections"], {"computer-network:u1": 0, "computer-network:u2": 1})
        self.assertIn("computer-network:u1: partial_pgvector_upsert", summary["errors"][0])
        self.assertEqual([call["chunk_id"] for call in ready_calls], ["chunk-u2"])

    def test_knowledge_rebuild_does_not_infer_owner_from_literal_url_source_id(self) -> None:
        def fake_resolve_collection_name(*, subject_id: str | None = None, user_id: str | None = None) -> str:
            return f"{subject_id}:{user_id or 'shared'}"

        grouped = knowledge_rebuild._group_chunks(
            [
                {
                    "id": "url-literal-chunk",
                    "notebook_id": "computer-network",
                    "source_type": "url",
                    "source_id": "https://example.test/private-notes",
                    "text": "用户导入的 URL 内容。",
                    "metadata": {},
                },
                {
                    "id": "owner-prefixed-chunk",
                    "notebook_id": "computer-network",
                    "source_type": "url",
                    "source_id": "u1:source",
                    "text": "用户 u1 导入的 URL 内容。",
                    "metadata": {},
                },
            ],
            fake_resolve_collection_name,
        )

        self.assertIn("computer-network:shared", grouped)
        self.assertIn("computer-network:u1", grouped)
        self.assertNotIn("computer-network:https", grouped)
        self.assertNotIn("user_id", grouped["computer-network:shared"][0]["metadata"])
        self.assertEqual(grouped["computer-network:shared"][0]["metadata"]["java_source_id"], "https://example.test/private-notes")
        self.assertEqual(grouped["computer-network:u1"][0]["metadata"]["user_id"], "u1")

    def test_knowledge_rebuild_loop_skips_when_embedding_runtime_is_not_ready(self) -> None:
        class OnePassStop:
            def __init__(self) -> None:
                self.wait_count = 0

            def is_set(self) -> bool:
                return self.wait_count > 0

            def wait(self, _seconds: float) -> bool:
                self.wait_count += 1
                return self.is_set()

        stop_event = OnePassStop()
        with (
            patch.dict(
                os.environ,
                {
                    "KNOWLEDGE_EMBEDDING_REBUILD_INITIAL_DELAY_SECONDS": "0",
                    "KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS": "1",
                },
            ),
            patch.object(knowledge_rebuild, "_embedding_runtime_ready", return_value=(False, "embedding_api_key_missing")),
            patch.object(knowledge_rebuild, "rebuild_pending_embeddings") as rebuild,
        ):
            knowledge_rebuild.rebuild_loop(stop_event)  # type: ignore[arg-type]

        rebuild.assert_not_called()

    def test_knowledge_rebuild_loop_runs_when_embedding_runtime_is_ready(self) -> None:
        class OnePassStop:
            def __init__(self) -> None:
                self.wait_count = 0

            def is_set(self) -> bool:
                return self.wait_count > 0

            def wait(self, _seconds: float) -> bool:
                self.wait_count += 1
                return self.is_set()

        stop_event = OnePassStop()
        with (
            patch.dict(
                os.environ,
                {
                    "KNOWLEDGE_EMBEDDING_REBUILD_INITIAL_DELAY_SECONDS": "0",
                    "KNOWLEDGE_EMBEDDING_REBUILD_INTERVAL_SECONDS": "1",
                },
            ),
            patch.object(knowledge_rebuild, "_embedding_runtime_ready", return_value=(True, "")),
            patch.object(knowledge_rebuild, "rebuild_pending_embeddings", return_value={"pending": 0}) as rebuild,
        ):
            knowledge_rebuild.rebuild_loop(stop_event)  # type: ignore[arg-type]

        rebuild.assert_called_once()

    def test_knowledge_rebuild_readiness_normalizes_string_false(self) -> None:
        with (
            patch.object(knowledge_rebuild, "ensure_backend_on_path"),
            patch.dict(
                "sys.modules",
                {
                    "app.services": _module(package=True),
                    "app.services.rag": _module(package=True),
                    "app.services.rag.embeddings": _module(
                        describe_embedding_model_readiness=lambda: {
                            "embedding_model_ready": "false",
                            "embedding_model_error": "embedding_api_key_missing",
                            "embedding_provider": "google",
                        }
                    ),
                },
            ),
        ):
            ready, reason = knowledge_rebuild._embedding_runtime_ready()

        self.assertFalse(ready)
        self.assertEqual(reason, "embedding_api_key_missing")

    def test_knowledge_rebuild_embedding_model_accepts_local_provider_name(self) -> None:
        with patch.dict(os.environ, {"LOCAL_EMBEDDING_MODEL": "local-smoke-embedding"}, clear=True):
            self.assertEqual(knowledge_rebuild._embedding_model({"metadata": {}}), "local-smoke-embedding")

    def test_knowledge_rebuild_fetches_generated_internal_backlog_contract(self) -> None:
        with patch.object(
            knowledge_rebuild,
            "_request_json",
            return_value={
                "chunks": [
                    {
                        "id": "chunk-1",
                        "notebook_id": "computer-network",
                        "source_type": "url",
                        "source_id": "u1:source",
                        "text": "HTTP 是应用层协议。",
                        "embedding_status": EMBEDDING_CHUNK_STATUSES["PENDING"],
                        "metadata": {"user_id": "u1"},
                        "vector_id": "chunk-1",
                    }
                ]
            },
        ) as request_json:
            chunks = knowledge_rebuild._fetch_backlog(
                "http://knowledge-service:8102",
                notebook_id="computer-network",
                limit=999,
                timeout_seconds=3,
            )

        self.assertLessEqual(EmbeddingBacklog.__required_keys__, set(request_json.return_value.keys()))
        self.assertLessEqual(EmbeddingChunk.__required_keys__, set(chunks[0].keys()))
        self.assertEqual(
            request_json.call_args.args[1],
            "http://knowledge-service:8102"
            + build_internal_api_path(
                "listKnowledgeEmbeddingBacklog",
                query={"limit": "500", "notebook_id": "computer-network"},
            ),
        )
        self.assertEqual(request_json.call_args.args[0], "GET")
        self.assertEqual(
            request_json.call_args.kwargs["expected_success_statuses"],
            INTERNAL_API_OPERATIONS["listKnowledgeEmbeddingBacklog"]["success_statuses"],
        )

    def test_knowledge_rebuild_marks_ready_with_generated_internal_request_contract(self) -> None:
        ready_chunk = {
            "id": "chunk-1",
            "notebook_id": "computer-network",
            "source_type": "url",
            "source_id": "u1:source",
            "text": "HTTP 是应用层协议。",
            "embedding_status": EMBEDDING_CHUNK_STATUSES["READY"],
            "metadata": {"collection": "computer-network:u1"},
            "vector_id": "vec-1",
            "embedding_model": "embedding-model",
        }
        with patch.object(knowledge_rebuild, "_request_json", return_value=ready_chunk) as request_json:
            result = knowledge_rebuild._mark_ready(
                "http://knowledge-service:8102",
                chunk_id="chunk-1",
                vector_id="vec-1",
                embedding_model="embedding-model",
                metadata={"collection": "computer-network:u1"},
                timeout_seconds=3,
            )

        payload = request_json.call_args.kwargs["payload"]
        self.assertLessEqual(EmbeddingReadyRequest.__required_keys__, set(payload.keys()))
        self.assertEqual(payload["vector_id"], "vec-1")
        self.assertEqual(payload["metadata"]["collection"], "computer-network:u1")
        self.assertLessEqual(EmbeddingChunk.__required_keys__, set(result.keys()))
        self.assertEqual(
            request_json.call_args.args[1],
            "http://knowledge-service:8102"
            + build_internal_api_path("markKnowledgeEmbeddingReady", {"chunk_id": "chunk-1"}),
        )
        self.assertEqual(request_json.call_args.args[0], "POST")
        self.assertEqual(
            request_json.call_args.kwargs["expected_success_statuses"],
            INTERNAL_API_OPERATIONS["markKnowledgeEmbeddingReady"]["success_statuses"],
        )

    def test_knowledge_rebuild_rejects_non_contract_success_status(self) -> None:
        class _Response:
            status = 201

            def __enter__(self) -> "_Response":
                return self

            def __exit__(self, *_args: object) -> None:
                return None

            def getcode(self) -> int:
                return self.status

            def read(self) -> bytes:
                return b'{"chunks":[]}'

        with patch.object(knowledge_rebuild.request, "urlopen", return_value=_Response()):
            with self.assertRaisesRegex(RuntimeError, "returned HTTP 201 .* expected 200"):
                knowledge_rebuild._request_json(
                    "GET",
                    "http://knowledge-service:8102/internal/knowledge/embedding/backlog",
                    expected_success_statuses=[200],
                    timeout_seconds=3,
                )

    def test_generated_python_runtime_exposes_internal_paths_and_ai_channels(self) -> None:
        self.assertEqual(
            build_internal_api_path(
                "listKnowledgeEmbeddingBacklog",
                query={"limit": 500, "notebook_id": "computer network"},
            ),
            "/internal/knowledge/embedding/backlog?limit=500&notebook_id=computer%20network",
        )
        self.assertEqual(
            build_internal_api_path("markKnowledgeEmbeddingReady", {"chunk_id": "chunk 1"}),
            "/internal/knowledge/embedding/chunks/chunk%201/ready",
        )
        with self.assertRaisesRegex(ValueError, "Unknown path param subject_id for markKnowledgeEmbeddingReady"):
            build_internal_api_path(
                "markKnowledgeEmbeddingReady",
                {"chunk_id": "chunk-1", "subject_id": "data-structure"},
            )
        with self.assertRaisesRegex(ValueError, "Unknown path param subject_id for markKnowledgeEmbeddingReady"):
            build_internal_api_path(
                "markKnowledgeEmbeddingReady",
                {"chunk_id": "chunk-1", "subject_id": ""},
            )
        with self.assertRaisesRegex(ValueError, "Missing path param chunk_id for markKnowledgeEmbeddingReady"):
            build_internal_api_path("markKnowledgeEmbeddingReady", {"chunk_id": ""})
        with self.assertRaisesRegex(ValueError, "Missing path param chunk_id for markKnowledgeEmbeddingReady"):
            build_internal_api_path("markKnowledgeEmbeddingReady", {"chunk_id": "   "})
        self.assertEqual(
            INTERNAL_API_OPERATIONS["searchAiWorkerPgvector"]["path"],
            "/internal/ai/vector-search",
        )
        self.assertEqual(
            INTERNAL_API_OPERATIONS["searchAiWorkerPgvector"]["query_parameters"],
            ["notebook_id", "query", "top_k", "user_id"],
        )
        self.assertEqual(
            build_internal_api_path(
                "searchAiWorkerPgvector",
                query={
                    "notebook_id": "data-structure",
                    "query": "HTTP 协议",
                    "top_k": 3,
                    "user_id": "u1",
                },
            ),
            "/internal/ai/vector-search?notebook_id=data-structure&query=HTTP%20%E5%8D%8F%E8%AE%AE&top_k=3&user_id=u1",
        )
        with self.assertRaisesRegex(ValueError, "Unknown query param subject_id for searchAiWorkerPgvector"):
            build_internal_api_path(
                "searchAiWorkerPgvector",
                query={"subject_id": "data-structure"},
            )
        with self.assertRaisesRegex(ValueError, "Unknown query param subject_id for searchAiWorkerPgvector"):
            build_internal_api_path(
                "searchAiWorkerPgvector",
                query={"subject_id": ""},
            )
        self.assertEqual(
            build_internal_api_path("getAiWorkerHealth"),
            "/internal/ai/health",
        )
        self.assertEqual(
            build_internal_api_request(
                "searchAiWorkerPgvector",
                query={
                    "notebook_id": "data-structure",
                    "query": "HTTP 协议",
                    "top_k": 3,
                    "user_id": "u1",
                },
            ),
            {
                "operation_id": "searchAiWorkerPgvector",
                "method": "GET",
                "path": "/internal/ai/vector-search?notebook_id=data-structure&query=HTTP%20%E5%8D%8F%E8%AE%AE&top_k=3&user_id=u1",
                "body": None,
                "success_statuses": [200],
            },
        )
        self.assertEqual(
            build_internal_api_request(
                "markKnowledgeEmbeddingReady",
                {"chunk_id": "chunk 1"},
                body={"vector_id": "vec-1"},
            ),
            {
                "operation_id": "markKnowledgeEmbeddingReady",
                "method": "POST",
                "path": "/internal/knowledge/embedding/chunks/chunk%201/ready",
                "body": {"vector_id": "vec-1"},
                "success_statuses": [200],
            },
        )
        self.assertEqual(
            build_public_api_request(
                "latestQuiz",
                {"user_id": "u1"},
                {"subject_id": "data-structure"},
            ),
            {
                "operation_id": "latestQuiz",
                "method": "GET",
                "path": "/users/u1/quiz/latest?subject_id=data-structure",
                "body": None,
                "success_statuses": [200],
            },
        )
        self.assertEqual(
            build_public_service_api_path(
                "latestQuiz",
                {"user_id": "u1"},
                {"subject_id": "data-structure"},
            ),
            "/api/users/u1/quiz/latest?subject_id=data-structure",
        )
        self.assertEqual(
            build_public_service_api_request(
                "latestQuiz",
                {"user_id": "u1"},
                {"subject_id": "data-structure"},
            ),
            {
                "operation_id": "latestQuiz",
                "method": "GET",
                "path": "/api/users/u1/quiz/latest?subject_id=data-structure",
                "body": None,
                "success_statuses": [200],
            },
        )
        self.assertEqual(ai_task_exchange("qaRequest"), "learning.ai")
        self.assertEqual(ai_task_routing_key("qaRequest"), "qa.request")
        self.assertEqual(AI_TASK_CHANNELS["practiceGenerateResult"]["routing_key"], "practice.generate.result")
        self.assertEqual(USER_STATUSES["ACTIVE"], "active")
        self.assertEqual(AI_WORKER_HEALTH_STATUSES["OK"], "ok")
        self.assertEqual(AI_WORKER_HEALTH_STATUSES["DEGRADED"], "degraded")
        self.assertEqual(CHAT_RESPONSE_QUESTION_TYPES["PRACTICE_GENERATION"], "practice_generation")
        self.assertEqual(CHAT_RESPONSE_ROUTES["PRACTICE"], "practice")
        self.assertEqual(LEARNING_EVENT_TYPES["INSUFFICIENT_EVIDENCE"], "insufficient_evidence")
        self.assertEqual(LEARNING_EVENT_TYPES["PRACTICE_ATTEMPT_SUBMITTED"], "practice_attempt_submitted")
        self.assertEqual(LANGSMITH_HEALTH_STATUSES["DISABLED"], "disabled")
        self.assertEqual(LANGSMITH_HEALTH_STATUSES["MISSING_API_KEY"], "missing_api_key")
        self.assertEqual(LANGSMITH_HEALTH_STATUSES["SDK_UNAVAILABLE"], "sdk_unavailable")

    def test_vector_search_internal_http_routes_use_generated_request_contract(self) -> None:
        health_request = build_internal_api_request("getAiWorkerHealth")
        vector_request = build_internal_api_request("searchAiWorkerPgvector")

        self.assertEqual(health_request["method"], "GET")
        self.assertEqual(vector_request["method"], "GET")
        self.assertEqual(vector_search.AI_WORKER_HEALTH_PATH, health_request["path"])
        self.assertEqual(vector_search.AI_WORKER_VECTOR_SEARCH_PATH, vector_request["path"])
        self.assertEqual(vector_search.AI_WORKER_HEALTH_SUCCESS_STATUS, health_request["success_statuses"][0])
        self.assertEqual(vector_search.AI_WORKER_VECTOR_SEARCH_SUCCESS_STATUS, vector_request["success_statuses"][0])

    def test_vector_search_internal_http_routes_reject_non_get_contracts(self) -> None:
        with patch.object(
            vector_search,
            "build_internal_api_request",
            return_value={
                "operation_id": "searchAiWorkerPgvector",
                "method": "POST",
                "path": "/internal/ai/vector-search",
            },
        ):
            with self.assertRaisesRegex(RuntimeError, "must be GET"):
                vector_search._contract_get_path("searchAiWorkerPgvector")

    def test_vector_search_internal_http_routes_reject_ambiguous_success_contracts(self) -> None:
        with patch.object(
            vector_search,
            "build_internal_api_request",
            return_value={
                "operation_id": "searchAiWorkerPgvector",
                "method": "GET",
                "path": "/internal/ai/vector-search",
                "success_statuses": [200, 202],
            },
        ):
            with self.assertRaisesRegex(RuntimeError, "exactly one success status"):
                vector_search._contract_get_path("searchAiWorkerPgvector")

    def test_worker_queue_bindings_use_generated_asyncapi_channels(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **_kwargs: object(),
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            request_channels = {name for name in AI_TASK_CHANNELS if name.endswith("Request")}
            result_channels = {name for name in AI_TASK_CHANNELS if name.endswith("Result")}
            expected_result_channels = {
                request_channel.removesuffix("Request") + "Result"
                for request_channel in request_channels
            }
            expected_bindings = {
                (
                    ai_task_routing_key(request_channel),
                    ai_task_routing_key(request_channel.removesuffix("Request") + "Result"),
                )
                for request_channel in request_channels
            }
            expected_queue_names = {
                "ai." + ai_task_routing_key(request_channel)
                for request_channel in request_channels
            }

            self.assertEqual(worker.EXCHANGE, ai_task_exchange("qaRequest"))
            self.assertEqual(result_channels, expected_result_channels)
            self.assertEqual(set(worker.REQUEST_BINDINGS.keys()), expected_queue_names)
            self.assertEqual(set(worker.REQUEST_BINDINGS.values()), expected_bindings)
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_request_queues_have_bound_dead_letter_queues(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **_kwargs: object(),
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            channel = _QueueTopologyRecordingChannel()

            for queue_name, (request_key, _result_key) in worker.REQUEST_BINDINGS.items():
                worker._declare_queue(channel, queue_name)
                worker._declare_dead_letter_queue(channel, queue_name, request_key)

            for queue_name, (request_key, _result_key) in worker.REQUEST_BINDINGS.items():
                self.assertIn(
                    {
                        "queue": queue_name,
                        "durable": True,
                        "arguments": {"x-dead-letter-exchange": f"{worker.EXCHANGE}.dlx"},
                    },
                    channel.declared_queues,
                )
                self.assertIn(
                    {"queue": f"{queue_name}.dlq", "durable": True, "arguments": None},
                    channel.declared_queues,
                )
                self.assertIn(
                    {
                        "queue": f"{queue_name}.dlq",
                        "exchange": f"{worker.EXCHANGE}.dlx",
                        "routing_key": request_key,
                    },
                    channel.bindings,
                )
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_main_declares_request_and_dead_letter_topology_from_generated_bindings(self) -> None:
        channel = _WorkerMainRecordingChannel()
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **_kwargs: object(),
            BlockingConnection=lambda _params: _module(channel=lambda: channel),
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            with (
                patch.object(worker, "maybe_start_internal_http_server"),
                patch.object(worker, "maybe_start_background_rebuilder"),
            ):
                worker.main()

            self.assertIn({"exchange": worker.EXCHANGE, "exchange_type": "direct", "durable": True}, channel.exchanges)
            self.assertIn({"exchange": f"{worker.EXCHANGE}.dlx", "exchange_type": "direct", "durable": True}, channel.exchanges)
            self.assertEqual(channel.prefetch_count, 1)
            self.assertTrue(channel.started)
            for queue_name, (request_key, _result_key) in worker.REQUEST_BINDINGS.items():
                self.assertIn(
                    {
                        "queue": queue_name,
                        "durable": True,
                        "arguments": {"x-dead-letter-exchange": f"{worker.EXCHANGE}.dlx"},
                    },
                    channel.declared_queues,
                )
                self.assertIn(
                    {"queue": f"{queue_name}.dlq", "durable": True, "arguments": None},
                    channel.declared_queues,
                )
                self.assertIn(
                    {"queue": queue_name, "exchange": worker.EXCHANGE, "routing_key": request_key},
                    channel.bindings,
                )
                self.assertIn(
                    {
                        "queue": f"{queue_name}.dlq",
                        "exchange": f"{worker.EXCHANGE}.dlx",
                        "routing_key": request_key,
                    },
                    channel.bindings,
                )
                self.assertIn(queue_name, channel.consumed_queues)
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_publishes_failed_result_for_invalid_command_with_task_id(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **kwargs: kwargs,
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            channel = _RecordingChannel()
            callback = worker._callback_for(channel, ai_task_routing_key("qaResult"))
            method = _module(delivery_tag="delivery-1")
            invalid_command = {
                "task_id": "job-contract-drift",
                "request_id": "req-contract-drift",
                "user_id": "u1",
                "session_id": "s1",
                "notebook_id": "data-structure",
                "task_type": "unexpected_task",
                "source_policy": "open_tools",
                "allow_web": False,
                "question": "解释 HTTP",
                "payload": {},
                "deadline_ms": 5000,
                "trace_context": {},
            }

            callback(channel, method, None, json.dumps(invalid_command).encode("utf-8"))

            self.assertEqual(channel.acked, ["delivery-1"])
            self.assertEqual(channel.nacked, [])
            self.assertEqual(len(channel.published), 1)
            published = channel.published[0]
            self.assertEqual(published["exchange"], worker.EXCHANGE)
            self.assertEqual(published["routing_key"], ai_task_routing_key("qaResult"))
            payload = json.loads(published["body"].decode("utf-8"))
            self.assertEqual(payload["task_id"], "job-contract-drift")
            self.assertEqual(payload["status"], "failed")
            self.assertEqual(payload["error"]["code"], "ai_task_contract_violation")
            self.assertEqual(payload["error"]["request_id"], "req-contract-drift")
            self.assertFalse(payload["error"]["retryable"])
            self.assertEqual(payload["metrics"]["policy_guard"], "ai_task_command_contract")
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_publishes_retryable_failed_result_when_dispatch_crashes(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **kwargs: kwargs,
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            channel = _RecordingChannel()
            command = _command(task_type="qa")
            callback = worker._callback_for(channel, ai_task_routing_key("qaResult"))
            method = _module(delivery_tag="delivery-1")

            with patch.object(worker, "dispatch_task", side_effect=RuntimeError("runtime boom")):
                callback(channel, method, None, command.model_dump_json().encode("utf-8"))

            self.assertEqual(channel.acked, ["delivery-1"])
            self.assertEqual(channel.nacked, [])
            self.assertEqual(len(channel.published), 1)
            payload = json.loads(channel.published[0]["body"].decode("utf-8"))
            self.assertEqual(payload["task_id"], command.task_id)
            self.assertEqual(payload["status"], "failed")
            self.assertEqual(payload["error"]["code"], "workflow_error")
            self.assertEqual(payload["error"]["request_id"], command.request_id)
            self.assertTrue(payload["error"]["retryable"])
            self.assertEqual(payload["metrics"]["policy_guard"], "ai_task_runtime_exception")
            self.assertEqual(payload["metrics"]["error_type"], "RuntimeError")
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_rejects_task_type_that_does_not_match_request_channel(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **kwargs: kwargs,
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            channel = _RecordingChannel()
            command = _command(task_type="qa")
            callback = worker._callback_for(channel, ai_task_routing_key("practiceGenerateResult"))
            method = _module(delivery_tag="delivery-1")

            with patch.object(worker, "dispatch_task") as dispatch_task:
                callback(channel, method, None, command.model_dump_json().encode("utf-8"))

            dispatch_task.assert_not_called()
            self.assertEqual(channel.acked, ["delivery-1"])
            self.assertEqual(channel.nacked, [])
            self.assertEqual(len(channel.published), 1)
            published = channel.published[0]
            self.assertEqual(published["routing_key"], ai_task_routing_key("practiceGenerateResult"))
            payload = json.loads(published["body"].decode("utf-8"))
            self.assertEqual(payload["task_id"], command.task_id)
            self.assertEqual(payload["status"], "failed")
            self.assertEqual(payload["error"]["code"], "ai_task_route_mismatch")
            self.assertEqual(payload["error"]["request_id"], command.request_id)
            self.assertFalse(payload["error"]["retryable"])
            self.assertEqual(payload["error"]["expected_task_type"], "practice_generation")
            self.assertEqual(payload["error"]["actual_task_type"], "qa")
            self.assertEqual(payload["error"]["result_routing_key"], "practice.generate.result")
            self.assertEqual(payload["metrics"]["policy_guard"], "ai_task_route_mismatch")
            self.assertEqual(payload["metrics"]["expected_task_type"], "practice_generation")
            self.assertEqual(payload["metrics"]["actual_task_type"], "qa")
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_requeues_command_when_result_publish_fails(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **kwargs: kwargs,
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            channel = _RecordingChannel(fail_publish=True)
            command = _command(task_type="qa")
            callback = worker._callback_for(channel, ai_task_routing_key("qaResult"))
            method = _module(delivery_tag="delivery-1")
            result = AiTaskResult(
                task_id=command.task_id,
                status="completed",
                final_response={"final_answer": "ok"},
                metrics={"request_id": command.request_id},
            )

            with patch.object(worker, "dispatch_task", return_value=result):
                callback(channel, method, None, command.model_dump_json().encode("utf-8"))

            self.assertEqual(channel.acked, [])
            self.assertEqual(channel.nacked, [{"delivery_tag": "delivery-1", "requeue": True}])
            self.assertEqual(channel.published, [])
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_worker_dead_letters_invalid_command_when_contract_failure_result_publish_fails(self) -> None:
        fake_pika = _module(
            URLParameters=lambda value: value,
            BasicProperties=lambda **kwargs: kwargs,
            BlockingConnection=lambda _params: None,
        )
        sys.modules.pop("app.worker", None)
        app_package = sys.modules.get("app")
        if app_package is not None and hasattr(app_package, "worker"):
            delattr(app_package, "worker")
        with patch.dict(sys.modules, {"pika": fake_pika}):
            worker = importlib.import_module("app.worker")

        try:
            channel = _RecordingChannel(fail_publish=True)
            callback = worker._callback_for(channel, ai_task_routing_key("qaResult"))
            method = _module(delivery_tag="delivery-1")
            invalid_command = {
                "task_id": "job-contract-drift",
                "request_id": "req-contract-drift",
                "user_id": "u1",
                "session_id": "s1",
                "notebook_id": "data-structure",
                "task_type": "unexpected_task",
                "source_policy": "open_tools",
                "allow_web": False,
                "question": "解释 HTTP",
                "payload": {},
                "deadline_ms": 5000,
                "trace_context": {},
            }

            callback(channel, method, None, json.dumps(invalid_command).encode("utf-8"))

            self.assertEqual(channel.acked, [])
            self.assertEqual(channel.nacked, [{"delivery_tag": "delivery-1", "requeue": False}])
            self.assertEqual(channel.published, [])
        finally:
            sys.modules.pop("app.worker", None)
            if app_package is not None and hasattr(app_package, "worker"):
                delattr(app_package, "worker")

    def test_vector_search_normalizes_pgvector_documents_for_internal_api(self) -> None:
        def fake_search_documents(**kwargs):
            self.assertEqual(kwargs["subject_id"], "computer-network")
            self.assertEqual(kwargs["user_id"], "u1")
            return [
                {
                    "doc_id": "vec-1",
                    "content": "HTTP 是应用层协议。",
                    "score": 0.87,
                    "metadata": {
                        "vector_id": "vec-1",
                        "chunk_id": "chunk-1",
                        "doc_type": "url",
                        "java_source_id": "u1:source",
                    },
                }
            ]

        with (
            patch.object(vector_search, "ensure_backend_on_path"),
            patch.dict(
                "sys.modules",
                {
                    "app.services": _module(package=True),
                    "app.services.rag": _module(package=True),
                    "app.services.rag.vector_store": _module(search_documents=fake_search_documents),
                },
            ),
        ):
            result = vector_search.search_vector_chunks(
                notebook_id="computer-network",
                user_id="u1",
                query="HTTP",
                top_k=5,
            )

        self.assertEqual(result["metadata"]["retrieval_runtime"], "pgvector")
        self.assertLessEqual(RetrievalContext.__required_keys__, set(result.keys()))
        self.assertLessEqual(EvidenceChunk.__required_keys__, set(result["chunks"][0].keys()))
        self.assertEqual(result["chunks"][0]["id"], "chunk-1")
        self.assertEqual(result["chunks"][0]["source_type"], "url")
        self.assertEqual(result["chunks"][0]["source_id"], "u1:source")
        self.assertEqual(result["chunks"][0]["metadata"]["subject_id"], "computer-network")
        self.assertEqual(result["chunks"][0]["metadata"]["notebook_id"], "computer-network")
        self.assertEqual(result["chunks"][0]["metadata"]["user_id"], "u1")

    def test_vector_search_marks_keyword_fallback_as_degraded_runtime(self) -> None:
        def fake_search_documents(**_kwargs):
            return [
                {
                    "doc_id": "vec-1",
                    "content": "HTTP 是应用层协议。",
                    "score": 0.72,
                    "metadata": {
                        "vector_id": "vec-1",
                        "doc_type": "url",
                        "source_id": "u1:source",
                        "retrieval_source": "keyword_fallback",
                    },
                }
            ]

        with (
            patch.object(vector_search, "ensure_backend_on_path"),
            patch.dict(
                "sys.modules",
                {
                    "app.services": _module(package=True),
                    "app.services.rag": _module(package=True),
                    "app.services.rag.vector_store": _module(search_documents=fake_search_documents),
                },
            ),
        ):
            result = vector_search.search_vector_chunks(
                notebook_id="computer-network",
                user_id="u1",
                query="HTTP",
                top_k=5,
            )

        self.assertEqual(result["chunks"][0]["metadata"]["retrieval_runtime"], "keyword_fallback")

    def test_health_payload_reports_embedding_readiness_without_network_check(self) -> None:
        with (
            patch.object(vector_search, "ensure_backend_on_path"),
            patch.dict(
                "sys.modules",
                {
                    "app.services": _module(package=True),
                    "app.services.rag": _module(package=True),
                    "app.services.rag.embeddings": _module(
                        describe_embedding_model_readiness=lambda: {
                            "embedding_model_ready": "false",
                            "embedding_model_error": "embedding_api_key_missing",
                            "embedding_provider": "google",
                        }
                    ),
                },
            ),
        ):
            payload = vector_search.health_payload()

        self.assertEqual(payload["status"], AI_WORKER_HEALTH_STATUSES["DEGRADED"])
        self.assertLessEqual(AiWorkerHealth.__required_keys__, set(payload.keys()))
        self.assertFalse(payload["embedding_model_ready"])
        self.assertEqual(payload["embedding_model_error"], "embedding_api_key_missing")

    def test_practice_generation_uses_question_generation_runtime(self) -> None:
        command = _command(
            task_type="practice_generation",
            payload={"subject_id": "forged-subject", "notebook_id": "forged-notebook"},
        )
        item = _practice_item()
        item["source_type"] = "legacy_graph"
        item["source_name"] = "LegacyQuestionGraph"

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=_practice_pack(item_payload=item)):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.metrics["runtime"], "question_generation_graph")
        self.assertEqual(result.metrics["generated_count"], 1)
        self.assertEqual(result.final_response["route"], "practice")
        self.assertEqual(result.final_response["quiz_request"]["action"], "generate_practice_pack")
        self.assertEqual(result.final_response["generation_status"]["status"], PRACTICE_GENERATION_STATUSES["COMPLETED"])
        self.assertEqual(result.quiz_items[0]["question_id"], "q1")
        self.assertEqual(result.quiz_items[0]["subject_id"], "data-structure")
        self.assertEqual(result.quiz_items[0]["notebook_id"], "data-structure")
        self.assertEqual(result.quiz_items[0]["source_type"], "ai_worker")
        self.assertEqual(result.quiz_items[0]["source_name"], "QuestionGenerationGraph")

    def test_practice_generation_normalizes_contract_enums_and_option_keys(self) -> None:
        command = _command(task_type="practice_generation")
        item = _practice_item()
        item["correct_option"] = "b"
        item["options"] = [
            {"key": "a", "text": "先进先出"},
            {"key": "b", "text": "后进先出"},
            {"key": "c", "text": "随机访问"},
            {"key": "d", "text": "按优先级"},
        ]
        item["subject_id"] = "wrong-subject"
        item["notebook_id"] = "wrong-notebook"
        pack = _practice_pack(
            quiz_request_payload={
                "action": "GENERATE_PRACTICE_PACK",
                "intent": "QUIZ_GENERATION",
                "source": "EXPLICIT_USER_INPUT",
                "question_type": "SINGLE_CHOICE",
                "difficulty": "ADAPTIVE",
                "target_module": "PRACTICE",
                "topic": "栈",
                "subject_id": "wrong-subject",
                "notebook_id": "computer-network",
            },
            item_payload=item,
            generation_status={"status": "COMPLETED"},
        )

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        quiz_request = result.final_response["quiz_request"]
        self.assertEqual(quiz_request["action"], QUIZ_REQUEST_ACTIONS["GENERATE_PRACTICE_PACK"])
        self.assertEqual(quiz_request["intent"], QUIZ_REQUEST_INTENTS["QUIZ_GENERATION"])
        self.assertEqual(quiz_request["source"], QUIZ_REQUEST_SOURCES["EXPLICIT_USER_INPUT"])
        self.assertEqual(quiz_request["question_type"], QUIZ_QUESTION_TYPES["SINGLE_CHOICE"])
        self.assertEqual(quiz_request["difficulty"], QUIZ_DIFFICULTIES["ADAPTIVE"])
        self.assertEqual(quiz_request["target_module"], QUIZ_TARGET_MODULES["PRACTICE"])
        self.assertEqual(quiz_request["subject_id"], "data-structure")
        self.assertEqual(quiz_request["notebook_id"], "data-structure")
        self.assertEqual(result.quiz_items[0]["correct_option"], QUIZ_OPTION_KEYS["B"])
        self.assertEqual(result.quiz_items[0]["subject_id"], "data-structure")
        self.assertEqual(result.quiz_items[0]["notebook_id"], "data-structure")
        self.assertEqual(
            [option["key"] for option in result.quiz_items[0]["options"]],
            [QUIZ_OPTION_KEYS["A"], QUIZ_OPTION_KEYS["B"], QUIZ_OPTION_KEYS["C"], QUIZ_OPTION_KEYS["D"]],
        )
        self.assertEqual(result.final_response["generation_status"]["status"], PRACTICE_GENERATION_STATUSES["COMPLETED"])

    def test_practice_generation_downgrades_fallback_success_to_degraded(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack(
            generation_status={
                "status": PRACTICE_GENERATION_STATUSES["FAILED"],
                "quality_passed": True,
                "ai_generation_failed": True,
                "fallback_count": 1,
                "generated_count": 1,
            }
        )

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.final_response["generation_status"]["status"], PRACTICE_GENERATION_STATUSES["DEGRADED"])
        self.assertEqual(result.quiz_items[0]["question_id"], "q1")

    def test_practice_generation_rejects_non_contract_quiz_request_enum(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack(quiz_request_payload={"action": "make_quiz", "topic": "栈"})

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_request.action", result.error["error"])

    def test_practice_generation_rejects_non_object_quiz_request(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack()
        pack.quiz_request = "generate-practice"

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_request must be an object", result.error["error"])

    def test_practice_generation_rejects_non_object_generation_status(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack()
        pack.generation_status = "completed"

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("generation_status must be an object", result.error["error"])

    def test_practice_generation_rejects_non_contract_option_key(self) -> None:
        command = _command(task_type="practice_generation")
        item = _practice_item()
        item["options"][0]["key"] = "AA"
        pack = _practice_pack(item_payload=item)

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0].options[0].key", result.error["error"])

    def test_practice_generation_rejects_blank_question(self) -> None:
        command = _command(task_type="practice_generation")
        item = _practice_item()
        item["question"] = " "
        pack = _practice_pack(item_payload=item)

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0].question must be non-empty", result.error["error"])

    def test_practice_generation_rejects_null_quiz_item(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack()
        pack.items = [None]

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0] must be an object", result.error["error"])

    def test_practice_generation_rejects_empty_quiz_item(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack(items_payload=[{}])

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0] must be a non-empty object", result.error["error"])

    def test_practice_generation_rejects_incomplete_options(self) -> None:
        command = _command(task_type="practice_generation")
        item = _practice_item()
        item["correct_option"] = "D"
        item["options"] = [
            {"key": "A", "text": "应用层"},
            {"key": "B", "text": "传输层"},
        ]
        pack = _practice_pack(item_payload=item)

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0].options must contain exactly A/B/C/D", result.error["error"])

    def test_practice_generation_rejects_null_quiz_option(self) -> None:
        command = _command(task_type="practice_generation")
        item = _practice_item()
        item["options"] = [
            {"key": "A", "text": "先进先出"},
            None,
            {"key": "B", "text": "后进先出"},
            {"key": "C", "text": "随机访问"},
            {"key": "D", "text": "按优先级"},
        ]
        pack = _practice_pack(item_payload=item)

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0].options[1] must be an object", result.error["error"])

    def test_practice_generation_rejects_blank_option_text(self) -> None:
        command = _command(task_type="practice_generation")
        item = _practice_item()
        item["options"][2]["text"] = ""
        pack = _practice_pack(item_payload=item)

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("quiz_items[0].options text must be non-empty for C", result.error["error"])

    def test_practice_generation_rejects_empty_completed_pack(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack(items_payload=[], generation_status={"status": "completed"})

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_contract_violation")
        self.assertFalse(result.error["retryable"])
        self.assertIn("must include quiz_items unless it needs clarification", result.error["error"])

    def test_practice_generation_failed_status_returns_failed_result(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack(
            items_payload=[],
            generation_status={"status": "failed"},
            errors=[{"message": "模型没有生成题目"}],
            message="",
        )

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "failed")
        self.assertEqual(result.error["reason"], "practice_generation_failed")
        self.assertFalse(result.error["retryable"])
        self.assertEqual(result.error["error"], "模型没有生成题目")
        self.assertEqual(result.metrics["generation_status"], PRACTICE_GENERATION_STATUSES["FAILED"])

    def test_practice_generation_allows_needs_clarification_without_items(self) -> None:
        command = _command(task_type="practice_generation")
        pack = _practice_pack(
            quiz_request_payload={"action": "generate_practice_pack", "topic": "栈", "need_clarification": True},
            items_payload=[],
            generation_status={"status": "needs_clarification"},
            message="需要先确认题量。",
        )

        with patch.object(runtime, "_invoke_existing_practice_generation_runtime", return_value=pack):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.quiz_items, [])
        self.assertEqual(result.final_response["generation_status"]["status"], PRACTICE_GENERATION_STATUSES["NEEDS_CLARIFICATION"])
        self.assertEqual(result.final_response["final_answer"], "需要先确认题量。")

    def test_practice_generation_runtime_disables_python_fact_persistence(self) -> None:
        command = _command(
            task_type="practice_generation",
            payload={
                "subject_id": "forged-subject",
                "notebook_id": "forged-notebook",
                "request_text": "围绕栈出 1 道题",
                "context": {"subject_name": "数据结构"},
            },
        )
        calls: list[dict[str, object]] = []

        def fake_create_pack_from_request(**kwargs):
            calls.append(kwargs)
            return _practice_pack()

        with (
            patch.object(runtime, "_ensure_backend_on_path"),
            patch.dict(
                sys.modules,
                {
                    "app.application": _module(package=True),
                    "app.application.practice": _module(package=True),
                    "app.application.practice.pack_service": _module(
                        create_pack_from_request=fake_create_pack_from_request
                    ),
                },
            ),
        ):
            pack = runtime._invoke_existing_practice_generation_runtime(command)

        self.assertEqual(pack.items[0].model_dump()["question_id"], "q1")
        self.assertEqual(calls[0]["user_id"], "u1")
        self.assertEqual(calls[0]["subject_id"], "data-structure")
        self.assertEqual(calls[0]["model_name"], "deepseek-v4-pro")
        self.assertFalse(calls[0]["persist_generated_facts"])

    def test_mastery_evaluation_uses_mastery_graph_runtime(self) -> None:
        command = _command(task_type="mastery_evaluation")

        with patch.object(runtime, "_invoke_existing_mastery_evaluation_runtime", return_value=_mastery_graph_result()):
            result = runtime.dispatch_task(command)

        self.assertEqual(result.status, "completed")
        self.assertEqual(result.metrics["runtime"], "mastery_evaluation_graph")
        self.assertEqual(result.metrics["mastery_update_count"], 1)
        self.assertEqual(result.final_response["route"], "mastery")
        self.assertEqual(result.final_response["mastery_updates"][0]["concept_id"], "HTTP")
        self.assertEqual(result.learning_events[0]["event_type"], "mastery_updated")

    def test_mastery_evaluation_normalizes_summary_context_to_command(self) -> None:
        command = _command(task_type="mastery_evaluation")
        graph_result = {
            **_mastery_graph_result(),
            "mastery_updates": [
                {
                    "concept_id": "HTTP",
                    "userId": "forged-user",
                    "subjectId": "wrong-subject",
                    "sessionId": "wrong-session",
                    "payload": {
                        "user_id": "payload-user",
                        "subject_id": "payload-subject",
                        "sessionId": "payload-session",
                    },
                }
            ],
            "mastery_snapshots": [
                {
                    "id": "snapshot-1",
                    "concept_id": "HTTP",
                    "user_id": "forged-user",
                    "subject_id": "wrong-subject",
                }
            ],
            "next_learning_actions": [
                {
                    "concept_id": "HTTP",
                    "action_type": "practice_variant",
                    "userId": "forged-user",
                    "subjectId": "wrong-subject",
                    "payload": {"user_id": "payload-user", "subject_id": "payload-subject"},
                }
            ],
            "recommendations": [
                "继续练习 HTTP。",
                {
                    "concept_id": "HTTP",
                    "userId": "forged-user",
                    "subjectId": "wrong-subject",
                    "payload": {"user_id": "payload-user", "subject_id": "payload-subject"},
                },
            ],
        }

        with patch.object(runtime, "_invoke_existing_mastery_evaluation_runtime", return_value=graph_result):
            result = runtime.dispatch_task(command)

        update = result.final_response["mastery_updates"][0]
        snapshot = result.final_response["mastery_snapshots"][0]
        next_action = result.final_response["next_actions"][0]
        recommendations = result.final_response["recommendations"]
        self.assertNotIn("userId", update)
        self.assertNotIn("subjectId", update)
        self.assertNotIn("sessionId", update)
        self.assertEqual(update["user_id"], "u1")
        self.assertEqual(update["subject_id"], "data-structure")
        self.assertEqual(update["session_id"], "s1")
        self.assertEqual(update["payload"]["user_id"], "u1")
        self.assertEqual(update["payload"]["subject_id"], "data-structure")
        self.assertEqual(update["payload"]["session_id"], "s1")
        self.assertEqual(snapshot["user_id"], "u1")
        self.assertEqual(snapshot["subject_id"], "data-structure")
        self.assertNotIn("userId", next_action)
        self.assertNotIn("subjectId", next_action)
        self.assertEqual(next_action["user_id"], "u1")
        self.assertEqual(next_action["subject_id"], "data-structure")
        self.assertEqual(next_action["payload"]["user_id"], "u1")
        self.assertEqual(next_action["payload"]["subject_id"], "data-structure")
        self.assertEqual(recommendations[0], "继续练习 HTTP。")
        self.assertEqual(recommendations[1]["user_id"], "u1")
        self.assertEqual(recommendations[1]["subject_id"], "data-structure")

    def test_mastery_evaluation_does_not_echo_consumed_learning_events(self) -> None:
        command = _command(
            task_type="mastery_evaluation",
            payload={
                "learning_events": [
                    {
                        "id": "consumed-1",
                        "event_type": "practice_attempt_submitted",
                        "user_id": "u1",
                        "concept_id": "HTTP",
                    }
                ]
            },
        )
        graph_result = {
            **_mastery_graph_result(),
            "learning_events": command.payload["learning_events"],
        }

        with patch.object(runtime, "_invoke_existing_mastery_evaluation_runtime", return_value=graph_result):
            result = runtime.dispatch_task(command)

        self.assertEqual([event["id"] for event in result.learning_events], ["event-1"])
        self.assertEqual(result.metrics["learning_event_count"], 1)

    def test_mastery_evaluation_normalizes_only_graph_output_learning_events(self) -> None:
        command = _command(task_type="mastery_evaluation")
        graph_result = {
            **_mastery_graph_result(),
            "output_learning_events": [
                {
                    "id": "consumed-1",
                    "event_type": "practice_attempt_submitted",
                    "user_id": "u1",
                    "concept_id": "HTTP",
                    "payload": {"subject_id": "computer-network"},
                },
                {
                    "id": "event-1",
                    "eventType": "mastery.updated",
                    "userId": "forged-user",
                    "subjectId": "wrong-subject",
                    "conceptId": "HTTP",
                    "sessionId": "forged-session",
                    "notebookId": "forged-notebook",
                    "hashKey": "graph-hash",
                    "payload": {
                        "p_mastery": 0.72,
                        "user_id": "payload-user",
                        "subject_id": "payload-subject",
                        "sessionId": "payload-session",
                        "notebookId": "payload-notebook",
                        "hashKey": "payload-hash",
                    },
                },
                {
                    "id": "event-2",
                    "eventType": "next.step.recommended",
                    "payload": {"concept_id": "HTTP", "subject_id": "computer-network"},
                },
            ],
        }

        with patch.object(runtime, "_invoke_existing_mastery_evaluation_runtime", return_value=graph_result):
            result = runtime.dispatch_task(command)

        self.assertEqual(
            [event["event_type"] for event in result.learning_events],
            ["mastery_updated", "next_step_recommended"],
        )
        self.assertNotIn("eventType", result.learning_events[0])
        self.assertNotIn("userId", result.learning_events[0])
        self.assertNotIn("subjectId", result.learning_events[0])
        self.assertNotIn("sessionId", result.learning_events[0])
        self.assertNotIn("notebookId", result.learning_events[0])
        self.assertNotIn("hashKey", result.learning_events[0])
        self.assertEqual(result.learning_events[0]["user_id"], "u1")
        self.assertEqual(result.learning_events[0]["subject_id"], "data-structure")
        self.assertEqual(result.learning_events[0]["hash_key"], "graph-hash")
        self.assertEqual(result.learning_events[0]["payload"]["user_id"], "u1")
        self.assertEqual(result.learning_events[0]["payload"]["subject_id"], "data-structure")
        self.assertEqual(result.learning_events[0]["payload"]["notebook_id"], "data-structure")
        self.assertEqual(result.learning_events[0]["payload"]["session_id"], "s1")
        self.assertEqual(result.learning_events[0]["payload"]["hash_key"], "graph-hash")
        self.assertNotIn("sessionId", result.learning_events[0]["payload"])
        self.assertNotIn("notebookId", result.learning_events[0]["payload"])
        self.assertNotIn("hashKey", result.learning_events[0]["payload"])
        self.assertEqual(result.learning_events[1]["user_id"], "u1")
        self.assertEqual(result.learning_events[1]["subject_id"], "data-structure")
        self.assertEqual(result.learning_events[1]["payload"]["session_id"], "s1")
        self.assertEqual(result.learning_events[1]["graph_run_id"], "job-1")
        self.assertEqual(result.metrics["learning_event_count"], 2)
        self.assertEqual(result.metrics["raw_learning_event_count"], 3)

    def test_mastery_evaluation_normalizes_java_input_learning_event_aliases(self) -> None:
        command = _command(task_type="mastery_evaluation")

        events = runtime._normalize_mastery_input_learning_events(
            command,
            [
                {
                    "id": "event-qa",
                    "eventType": "qa.exposure",
                    "userId": "forged-user",
                    "subjectId": "wrong-subject",
                    "payload": {
                        "knowledge_point": "HTTP",
                        "user_id": "payload-user",
                        "subject_id": "payload-subject",
                    },
                },
                {
                    "id": "event-attempt",
                    "event_type": "practice-attempt",
                    "user_id": "u2",
                    "subject_id": "wrong-subject",
                    "graphRunId": "run-practice",
                    "payload": {"concept_id": "TCP", "hashKey": "attempt-hash"},
                },
                {
                    "id": "event-output",
                    "event_type": "mastery.updated",
                    "user_id": "u1",
                    "payload": {"concept_id": "HTTP"},
                },
            ],
        )

        self.assertEqual([event["event_type"] for event in events], ["evidence_used", "practice_attempt_submitted"])
        self.assertNotIn("eventType", events[0])
        self.assertNotIn("userId", events[0])
        self.assertNotIn("subjectId", events[0])
        self.assertEqual(events[0]["user_id"], "u1")
        self.assertEqual(events[0]["subject_id"], "data-structure")
        self.assertEqual(events[0]["payload"]["user_id"], "u1")
        self.assertEqual(events[0]["payload"]["subject_id"], "data-structure")
        self.assertEqual(events[0]["graph_run_id"], "job-1")
        self.assertEqual(events[0]["concept_id"], "HTTP")
        self.assertEqual(events[1]["user_id"], "u1")
        self.assertEqual(events[1]["subject_id"], "data-structure")
        self.assertEqual(events[1]["graph_run_id"], "run-practice")
        self.assertEqual(events[1]["payload"]["hash_key"], "attempt-hash")

    def test_mastery_evaluation_flat_attempt_payload_parses_string_booleans(self) -> None:
        command = _command(
            task_type="mastery_evaluation",
            payload={
                "attempt_id": "attempt-string-false",
                "user_id": "payload-user",
                "session_id": "payload-session",
                "subject_id": "payload-subject",
                "question_id": "q-http",
                "knowledge_point": "HTTP",
                "selected_option": "B",
                "is_correct": "false",
            },
        )

        attempts = runtime._attempt_payloads_from_command(command)

        self.assertEqual(attempts[0]["attempt_id"], "attempt-string-false")
        self.assertEqual(attempts[0]["user_id"], "u1")
        self.assertEqual(attempts[0]["session_id"], "s1")
        self.assertEqual(attempts[0]["subject_id"], "data-structure")
        self.assertFalse(attempts[0]["is_correct"])
        self.assertEqual(attempts[0]["score"], 0.0)

    def test_mastery_evaluation_explicit_attempt_payloads_use_command_identity_context(self) -> None:
        command = _command(
            task_type="mastery_evaluation",
            payload={
                "subject_id": "computer-network",
                "attempt_payloads": [
                    {
                        "attempt_id": "attempt-explicit",
                        "user_id": "forged-user",
                        "session_id": "forged-session",
                        "subject_id": "wrong-subject",
                        "question_id": "q-http",
                        "knowledge_point": "HTTP",
                        "is_correct": True,
                    }
                ],
                "attempt": {
                    "attempt_id": "attempt-ignored",
                    "user_id": "ignored-user",
                    "session_id": "ignored-session",
                    "subject_id": "ignored-subject",
                },
            },
        )

        attempts = runtime._attempt_payloads_from_command(command)

        self.assertEqual(attempts[0]["attempt_id"], "attempt-explicit")
        self.assertEqual(attempts[0]["user_id"], "u1")
        self.assertEqual(attempts[0]["session_id"], "s1")
        self.assertEqual(attempts[0]["subject_id"], "data-structure")
        self.assertEqual(attempts[0]["question_id"], "q-http")
        self.assertEqual(len(attempts), 1)

    def test_mastery_evaluation_runtime_uses_read_only_graph_boundary(self) -> None:
        command = _command(
            task_type="mastery_evaluation",
            payload={
                "learning_events": [
                    {
                        "id": "event-qa",
                        "eventType": "qa.exposure",
                        "payload": {"knowledge_point": "HTTP", "subject_id": "computer-network"},
                    },
                    {
                        "id": "event-output",
                        "event_type": "mastery.updated",
                        "payload": {"concept_id": "HTTP"},
                    },
                ],
                "attempt_id": "attempt-string-false",
                "question_id": "q-http",
                "knowledge_point": "HTTP",
                "is_correct": "false",
                "consumed_event_ids": ["already-consumed"],
            },
        )
        calls: list[dict[str, object]] = []

        class Graph:
            def compile(self):
                calls.append({"compile": True})
                return self

            def invoke(self, state):
                calls.append({"state": state})
                return _mastery_graph_result()

        def fake_build_graph(**kwargs):
            calls.append({"build_kwargs": kwargs})
            return Graph()

        def forbidden_build_production_graph(**_kwargs):
            raise AssertionError("ai-worker mastery runtime must not use repository-backed production graph")

        with (
            patch.object(runtime, "_ensure_backend_on_path"),
            patch.dict(
                sys.modules,
                {
                    "app.orchestration": _module(package=True),
                    "app.orchestration.graphs": _module(package=True),
                    "app.orchestration.graphs.mastery": _module(package=True),
                    "app.orchestration.graphs.mastery.graph": _module(
                        build_graph=fake_build_graph,
                        build_production_graph=forbidden_build_production_graph,
                    ),
                },
            ),
        ):
            graph_result = runtime._invoke_existing_mastery_evaluation_runtime(command)

        self.assertEqual(graph_result["mastery_updates"][0]["concept_id"], "HTTP")
        self.assertEqual(calls[0], {"build_kwargs": {}})
        self.assertEqual(calls[1], {"compile": True})
        state = calls[2]["state"]
        self.assertEqual(state["run_id"], "job-1")
        self.assertEqual(state["user_id"], "u1")
        self.assertEqual(state["source_policy"], "open_tools")
        self.assertEqual(state["consumed_signal_ids"], ["already-consumed"])
        self.assertEqual([event["event_type"] for event in state["learning_events"]], ["evidence_used"])
        self.assertEqual(state["learning_events"][0]["concept_id"], "HTTP")
        self.assertEqual(state["attempt_payloads"][0]["attempt_id"], "attempt-string-false")
        self.assertEqual(state["attempt_payloads"][0]["user_id"], "u1")
        self.assertEqual(state["attempt_payloads"][0]["session_id"], "s1")
        self.assertEqual(state["attempt_payloads"][0]["subject_id"], "data-structure")
        self.assertFalse(state["attempt_payloads"][0]["is_correct"])
        self.assertEqual(state["attempt_payloads"][0]["score"], 0.0)


def _command(
    *,
    source_policy: str = "open_tools",
    allow_web: bool = False,
    task_type: str = "qa",
    payload: dict | None = None,
    deadline_ms: int = 5000,
) -> AiTaskCommand:
    return AiTaskCommand.model_validate(
        {
            "task_id": "job-1",
            "request_id": "req-1",
            "user_id": "u1",
            "session_id": "s1",
            "notebook_id": "data-structure",
            "task_type": task_type,
            "source_policy": source_policy,
            "allow_web": allow_web,
            "question": "解释 HTTP",
            "chat_model": "deepseek-v4-pro",
            "payload": payload or {},
            "deadline_ms": deadline_ms,
            "trace_context": {},
        }
    )


def _execution(answer: str):
    class Dumpable:
        def __init__(self, payload):
            self.payload = payload

        def model_dump(self, mode: str = "json"):
            return dict(self.payload)

    class Execution:
        session_id = "s1"
        question_type = "concept"
        route = "explain"
        final_answer = answer
        explanation = Dumpable({"topic": "HTTP", "thinking": answer, "steps": [answer]})
        memory = Dumpable({})
        quiz_items = []

    return Execution()


def _module(package: bool = False, **attrs):
    class Module:
        pass

    module = Module()
    if package:
        module.__path__ = []
    for key, value in attrs.items():
        setattr(module, key, value)
    return module


class _RecordingChannel:
    def __init__(self, *, fail_publish: bool = False):
        self.published = []
        self.acked = []
        self.nacked = []
        self.fail_publish = fail_publish

    def basic_publish(self, **kwargs):
        if self.fail_publish:
            raise RuntimeError("result publish failed")
        self.published.append(kwargs)

    def basic_ack(self, *, delivery_tag):
        self.acked.append(delivery_tag)

    def basic_nack(self, *, delivery_tag, requeue):
        self.nacked.append({"delivery_tag": delivery_tag, "requeue": requeue})


class _QueueTopologyRecordingChannel:
    def __init__(self):
        self.declared_queues = []
        self.bindings = []

    def queue_declare(self, *, queue, durable, arguments=None):
        self.declared_queues.append({"queue": queue, "durable": durable, "arguments": arguments})

    def queue_bind(self, *, queue, exchange, routing_key):
        self.bindings.append({"queue": queue, "exchange": exchange, "routing_key": routing_key})


class _WorkerMainRecordingChannel(_QueueTopologyRecordingChannel):
    def __init__(self):
        super().__init__()
        self.exchanges = []
        self.consumed_queues = []
        self.prefetch_count = None
        self.started = False

    def exchange_declare(self, *, exchange, exchange_type, durable):
        self.exchanges.append({"exchange": exchange, "exchange_type": exchange_type, "durable": durable})

    def basic_consume(self, *, queue, on_message_callback, auto_ack):
        self.consumed_queues.append(queue)
        self.last_callback = on_message_callback
        self.last_auto_ack = auto_ack

    def basic_qos(self, *, prefetch_count):
        self.prefetch_count = prefetch_count

    def start_consuming(self):
        self.started = True


def _practice_item() -> dict:
    return {
        "question_id": "q1",
        "question": "栈的访问规则是什么？",
        "options": [
            {"key": "A", "text": "先进先出"},
            {"key": "B", "text": "后进先出"},
            {"key": "C", "text": "随机访问"},
            {"key": "D", "text": "按优先级"},
        ],
        "correct_option": "B",
        "explanation": "栈是后进先出。",
        "knowledge_point": "栈",
        "source_name": "QuestionGenerationGraph",
    }


def _practice_pack(
    *,
    quiz_request_payload: dict | None = None,
    item_payload: dict | None = None,
    items_payload: list[dict] | None = None,
    generation_status: dict | None = None,
    errors: list[dict] | None = None,
    message: str = "已生成新的练习题。",
):
    quiz_request_payload = quiz_request_payload or {"action": "generate_practice_pack", "topic": "栈"}
    if items_payload is None:
        items_payload = [item_payload or _practice_item()]
    status_payload = generation_status if generation_status is not None else {"quality_passed": True}
    pack_errors = errors or []
    pack_message = message

    class Dumpable:
        def __init__(self, payload):
            self.payload = payload

        def model_dump(self, mode: str = "json"):
            return dict(self.payload)

    class Pack:
        subject_id = "data-structure"
        quiz_request = Dumpable(quiz_request_payload)
        quiz_clarification = None
        items = [Dumpable(item) for item in items_payload]
        generation_status = status_payload
        errors = pack_errors
        message = pack_message

    return Pack()


def _mastery_graph_result() -> dict:
    return {
        "final_response": {
            "answer": "MasteryEvaluationGraph 已完成 1 个概念的掌握度更新。",
            "ui_payload": {"target_graph_type": "mastery"},
        },
        "mastery_updates": [
            {
                "concept_id": "HTTP",
                "user_id": "u1",
                "subject_id": "data-structure",
                "previous_p_mastery": 0.5,
                "p_mastery": 0.62,
                "delta": 0.12,
                "status": "learning",
            }
        ],
        "mastery_snapshots": [
            {
                "id": "snapshot-1",
                "concept_id": "HTTP",
                "user_id": "u1",
                "subject_id": "data-structure",
                "p_mastery": 0.62,
                "status": "learning",
            }
        ],
        "mastery_snapshot_ids": ["snapshot-1"],
        "next_learning_actions": [{"concept_id": "HTTP", "action_type": "practice_variant"}],
        "output_learning_events": [
            {
                "id": "event-1",
                "event_type": "mastery_updated",
                "user_id": "u1",
                "concept_id": "HTTP",
                "payload": {"p_mastery": 0.62},
            }
        ],
    }


if __name__ == "__main__":
    unittest.main()
