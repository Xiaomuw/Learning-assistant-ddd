from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.chat.jobs import run_chat_async_job_retry, schedule_chat_async_job_retry
from app.application.errors import NotFoundError, ValidationError
from app.shared.schemas.contracts import ChatExecutionResult, ExplanationPayload, UserMemoryRecord


def _failed_job() -> dict:
    return {
        "job_id": "job-1",
        "user_id": "u1",
        "session_id": "s1",
        "request_id": "r1",
        "status": "failed",
        "request_payload": {
            "user_id": "u1",
            "session_id": "s1",
            "question": "解释 HTTP",
            "subject_id": "computer-network",
            "allow_web": False,
            "thinking_mode": False,
            "client_request_id": "client-1",
        },
    }


class ChatAsyncJobRetryServiceTest(unittest.TestCase):
    def test_schedule_retry_requires_failed_job_with_payload(self) -> None:
        with (
            patch("app.application.chat.jobs.get_chat_async_job_by_id", return_value={**_failed_job(), "status": "completed"}),
            patch("app.application.chat.jobs.mark_chat_async_job_pending_for_retry") as mocked_pending,
        ):
            with self.assertRaises(ValidationError):
                schedule_chat_async_job_retry(job_id="job-1")

        mocked_pending.assert_not_called()

    def test_schedule_retry_marks_job_pending(self) -> None:
        pending_job = {**_failed_job(), "status": "pending", "request_id": "retry-r1"}
        with (
            patch("app.application.chat.jobs.get_chat_async_job_by_id", return_value=_failed_job()),
            patch("app.application.chat.jobs._retry_request_id", return_value="retry-r1"),
            patch("app.application.chat.jobs.mark_chat_async_job_pending_for_retry", return_value=pending_job) as mocked_pending,
        ):
            result = schedule_chat_async_job_retry(job_id="job-1")

        self.assertEqual(result["status"], "pending")
        mocked_pending.assert_called_once_with(job_id="job-1", request_id="retry-r1", trace_id="retry-r1")

    def test_schedule_retry_maps_missing_job(self) -> None:
        with patch("app.application.chat.jobs.get_chat_async_job_by_id", return_value=None):
            with self.assertRaises(NotFoundError):
                schedule_chat_async_job_retry(job_id="missing")

    def test_run_retry_marks_completed(self) -> None:
        result = ChatExecutionResult(
            session_id="s1",
            question_type="concept",
            route="explain",
            final_answer="HTTP 是应用层协议",
            explanation=ExplanationPayload(topic="HTTP", thinking="", steps=[], mistakes="", similar=[]),
            quiz_items=[],
            memory=UserMemoryRecord(),
        )
        final_state = {"execution_mode": "orchestrator_graph", "source_usage": "internal"}

        with (
            patch("app.application.chat.jobs.get_chat_async_job_by_id", return_value={**_failed_job(), "request_id": "retry-r1"}),
            patch("app.application.chat.jobs.run_chat_once_with_state", return_value=(result, final_state)) as mocked_run,
            patch("app.application.chat.jobs.mark_chat_async_job_completed") as mocked_completed,
            patch("app.application.chat.jobs.mark_chat_async_job_failed") as mocked_failed,
        ):
            run_chat_async_job_retry(job_id="job-1")

        mocked_run.assert_called_once()
        self.assertEqual(mocked_run.call_args.kwargs["user_id"], "u1")
        self.assertEqual(mocked_run.call_args.kwargs["question"], "解释 HTTP")
        self.assertEqual(mocked_run.call_args.kwargs["request_id"], "retry-r1")
        mocked_completed.assert_called_once()
        self.assertEqual(mocked_completed.call_args.kwargs["job_id"], "job-1")
        self.assertEqual(mocked_completed.call_args.kwargs["result"]["final_answer"], "HTTP 是应用层协议")
        mocked_failed.assert_not_called()

    def test_run_retry_marks_failed_with_safe_error_payload(self) -> None:
        with (
            patch("app.application.chat.jobs.get_chat_async_job_by_id", return_value={**_failed_job(), "request_id": "retry-r1"}),
            patch("app.application.chat.jobs.run_chat_once_with_state", side_effect=RuntimeError("secret-token should not leak")),
            patch("app.application.chat.jobs.mark_chat_async_job_completed") as mocked_completed,
            patch("app.application.chat.jobs.mark_chat_async_job_failed") as mocked_failed,
        ):
            run_chat_async_job_retry(job_id="job-1")

        mocked_completed.assert_not_called()
        mocked_failed.assert_called_once()
        error_payload = mocked_failed.call_args.kwargs["error"]
        self.assertEqual(error_payload["code"], "workflow_error")
        self.assertNotIn("secret-token", str(error_payload))


if __name__ == "__main__":
    unittest.main()
