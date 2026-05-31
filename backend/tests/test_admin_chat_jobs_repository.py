from __future__ import annotations

import os
import sys
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch

from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.infrastructure.db.database import Base
from app.infrastructure.db.models import ChatAsyncJobModel
from app.infrastructure.db.repositories.admin_chat_jobs import (
    get_admin_chat_async_job_record,
    list_admin_chat_async_job_records,
)


class AdminChatJobsRepositoryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.engine = create_engine("sqlite+pysqlite:///:memory:", future=True)
        self.SessionLocal = sessionmaker(bind=self.engine, expire_on_commit=False, future=True)
        self.tables = [ChatAsyncJobModel.__table__]
        Base.metadata.create_all(bind=self.engine, tables=self.tables)

        with self.session_scope() as session:
            session.add(
                ChatAsyncJobModel(
                    job_id="job-completed",
                    user_id="u1",
                    session_id="s1",
                    request_id="r1",
                    status="completed",
                    route="qagraph",
                    request_payload={"message": "敏感问题正文", "api_key": "secret-token"},
                    result_json={"final_answer": "敏感答案正文", "route": "qagraph"},
                    final_answer="敏感答案正文",
                )
            )
            session.add(
                ChatAsyncJobModel(
                    job_id="job-failed",
                    user_id="u1",
                    session_id="s1",
                    request_id="r2",
                    status="failed",
                    route="qagraph",
                    error_code="provider_error",
                    error_message="bad api_key secret-token",
                    error_json={"secret": "secret-token", "reason": "provider_error"},
                )
            )
            session.add(
                ChatAsyncJobModel(
                    job_id="job-legacy-sensitive-labels",
                    user_id="u1",
                    session_id="s1",
                    request_id="r5",
                    status="failed api_key=secret-token",
                    route="tool_input=secret-token",
                    error_code="provider_error api_key secret-token",
                    error_message="bad api_key secret-token",
                )
            )
            session.add(
                ChatAsyncJobModel(
                    job_id="job-sensitive-identifiers-api_key-secret-token",
                    user_id="user api_key=secret-token",
                    session_id="session api_key=secret-token",
                    conversation_id="conversation api_key=secret-token",
                    client_request_id="client api_key=secret-token",
                    request_id="/tmp/request-secret-token.json",
                    trace_id="trace api_key=secret-token",
                    status="pending",
                )
            )
            session.add(
                ChatAsyncJobModel(
                    job_id="job-other-user",
                    user_id="u2",
                    session_id="s2",
                    request_id="r3",
                    status="pending",
                )
            )
            session.add(
                ChatAsyncJobModel(
                    job_id="job-plain-error",
                    user_id="u3",
                    session_id="s3",
                    request_id="r4",
                    status="failed",
                    route="qagraph",
                    error_code="workflow_error",
                    error_message="timeout while answering 用户原始问题正文",
                    error_json={"message": "timeout while answering 用户原始问题正文"},
                )
            )

    def tearDown(self) -> None:
        Base.metadata.drop_all(bind=self.engine, tables=self.tables)
        self.engine.dispose()

    @contextmanager
    def session_scope(self):
        session = self.SessionLocal()
        try:
            yield session
            session.commit()
        except Exception:
            session.rollback()
            raise
        finally:
            session.close()

    def test_list_jobs_filters_and_omits_raw_payloads(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_chat_jobs.session_scope", self.session_scope):
            result = list_admin_chat_async_job_records(user_id="u1", limit=10, offset=0)

        payload = result.model_dump()
        self.assertEqual(payload["total"], 3)
        self.assertEqual(
            {item["job_id"] for item in payload["jobs"]},
            {"job-completed", "job-failed", "job-legacy-sensitive-labels"},
        )
        self.assertNotIn("敏感问题正文", str(payload))
        self.assertNotIn("敏感答案正文", str(payload))
        self.assertNotIn("secret-token", str(payload))
        self.assertEqual(
            [item for item in payload["jobs"] if item["job_id"] == "job-failed"][0]["error_message"],
            "[redacted]",
        )
        legacy = [item for item in payload["jobs"] if item["job_id"] == "job-legacy-sensitive-labels"][0]
        self.assertEqual(legacy["status"], "other")
        self.assertEqual(legacy["route"], "other")
        self.assertEqual(legacy["error_code"], "other")

    def test_list_jobs_sanitizes_sensitive_trace_identifiers(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_chat_jobs.session_scope", self.session_scope):
            result = list_admin_chat_async_job_records(user_id="user api_key=secret-token", limit=10, offset=0)

        payload = result.model_dump()
        self.assertEqual(payload["total"], 1)
        job = payload["jobs"][0]
        self.assertEqual(job["job_id"], "other")
        self.assertEqual(job["user_id"], "other")
        self.assertEqual(job["session_id"], "other")
        self.assertEqual(job["conversation_id"], "other")
        self.assertEqual(job["client_request_id"], "other")
        self.assertEqual(job["request_id"], "other")
        self.assertEqual(job["trace_id"], "other")
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("/tmp", str(payload))

    def test_detail_hides_plain_error_message_text(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_chat_jobs.session_scope", self.session_scope):
            detail = get_admin_chat_async_job_record("job-plain-error")

        payload = detail.model_dump()
        self.assertEqual(payload["job"]["error_code"], "workflow_error")
        self.assertEqual(payload["job"]["error_message"], "[redacted]")
        self.assertEqual(payload["error_keys"], ["[redacted_key]"])
        self.assertNotIn("用户原始问题正文", str(payload))
        self.assertNotIn("timeout while answering", str(payload))

    def test_detail_returns_key_summary_without_sensitive_values_or_keys(self) -> None:
        with patch("app.infrastructure.db.repositories.admin_chat_jobs.session_scope", self.session_scope):
            detail = get_admin_chat_async_job_record("job-completed")

        payload = detail.model_dump()
        self.assertEqual(payload["job"]["final_answer_chars"], len("敏感答案正文"))
        self.assertEqual(payload["request_payload_keys"], ["[redacted_key]"])
        self.assertEqual(payload["result_keys"], ["[redacted_key]", "route"])
        self.assertNotIn("api_key", str(payload))
        self.assertNotIn("message", payload["request_payload_keys"])
        self.assertNotIn("final_answer", payload["result_keys"])
        self.assertNotIn("secret-token", str(payload))
        self.assertNotIn("敏感问题正文", str(payload))
        self.assertNotIn("敏感答案正文", str(payload))


if __name__ == "__main__":
    unittest.main()
