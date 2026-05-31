from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.errors import ValidationError
from app.application.mastery.service import trigger_mastery_re_evaluation


class FakeCompiledGraph:
    def __init__(self, output: dict) -> None:
        self.output = output
        self.invoked_state: dict | None = None

    def invoke(self, state: dict) -> dict:
        self.invoked_state = state
        return self.output


class FakeGraph:
    def __init__(self, output: dict) -> None:
        self.compiled = FakeCompiledGraph(output)

    def compile(self) -> FakeCompiledGraph:
        return self.compiled


class FakeGraphFactory:
    def __init__(self, output: dict) -> None:
        self.output = output
        self.subject_id: str | None = None
        self.graph: FakeGraph | None = None

    def __call__(self, *, subject_id: str | None = None) -> FakeGraph:
        self.subject_id = subject_id
        self.graph = FakeGraph(self.output)
        return self.graph


class MasteryReevaluationServiceTest(unittest.TestCase):
    def test_trigger_mastery_re_evaluation_returns_safe_counts(self) -> None:
        factory = FakeGraphFactory(
            {
                "mastery_updates": [
                    {"concept_id": "HTTP", "payload": {"question": "敏感题干"}},
                    {"concept_id": "DNS"},
                ],
                "mastery_snapshot_ids": ["snapshot-1", "snapshot-2"],
                "consumed_signal_ids": ["attempt-1", "attempt-1", "event-2"],
                "errors": [{"code": "warning"}],
            }
        )

        result = trigger_mastery_re_evaluation(
            user_id=" u1 ",
            subject_id=" network ",
            graph_factory=factory,
        )

        self.assertEqual(factory.subject_id, "network")
        self.assertEqual(result.user_id, "u1")
        self.assertEqual(result.subject_id, "network")
        self.assertEqual(result.updated_count, 2)
        self.assertEqual(result.snapshot_count, 2)
        self.assertEqual(result.consumed_signal_count, 2)
        self.assertEqual(result.warning_count, 1)
        self.assertTrue(result.run_id.startswith("admin-mastery:"))
        self.assertIsNotNone(factory.graph)
        assert factory.graph is not None
        self.assertEqual(factory.graph.compiled.invoked_state["user_id"], "u1")
        self.assertEqual(factory.graph.compiled.invoked_state["notebook_id"], "network")

    def test_trigger_mastery_re_evaluation_rejects_blank_user_id(self) -> None:
        with self.assertRaises(ValidationError):
            trigger_mastery_re_evaluation(user_id=" ")


if __name__ == "__main__":
    unittest.main()

