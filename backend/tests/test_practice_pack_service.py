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

from app.application.practice.pack_service import PracticePackService
from app.orchestration.graphs.question_generation.adapter import LegacyPracticeQuestionCandidateGenerator
from app.shared.schemas.contracts import QuizRequestResolution


class PracticePackServiceTest(unittest.TestCase):
    def test_default_generation_uses_production_graph(self) -> None:
        calls: list[str] = []

        with (
            patch("app.application.practice.pack_service.resolve_quiz_request", return_value=_quiz_request()),
            patch("app.application.practice.pack_service.build_production_graph", return_value=_graph("production", calls)),
            patch("app.application.practice.pack_service.build_graph", return_value=_graph("in_memory", calls)),
        ):
            PracticePackService().create_pack_from_request(
                user_id="u1",
                session_id="s1",
                subject_id="data-structure",
                request_text="围绕栈出 1 道题",
            )

        self.assertEqual(calls, ["production"])

    def test_can_disable_generation_fact_persistence_for_ai_worker_boundary(self) -> None:
        calls: list[str] = []

        with (
            patch("app.application.practice.pack_service.resolve_quiz_request", return_value=_quiz_request()),
            patch("app.application.practice.pack_service.build_production_graph", return_value=_graph("production", calls)),
            patch("app.application.practice.pack_service.build_graph", return_value=_graph("in_memory", calls)),
        ):
            PracticePackService().create_pack_from_request(
                user_id="u1",
                session_id="s1",
                subject_id="data-structure",
                request_text="围绕栈出 1 道题",
                persist_generated_facts=False,
            )

        self.assertEqual(calls, ["in_memory"])

    def test_worker_boundary_uses_question_generation_graph_without_fact_persistence(self) -> None:
        calls: list[dict[str, object]] = []

        def fake_build_graph(**kwargs):
            calls.append({"builder": "in_memory", "kwargs": kwargs})
            return _recording_graph(calls)

        def forbidden_build_production_graph(**_kwargs):
            raise AssertionError("AI Worker practice generation must not use the repository-backed production graph")

        with (
            patch("app.application.practice.pack_service.resolve_quiz_request", return_value=_quiz_request()),
            patch("app.application.practice.pack_service.resolve_practice_generation_model", return_value="model-from-settings"),
            patch("app.application.practice.pack_service.build_production_graph", side_effect=forbidden_build_production_graph),
            patch("app.application.practice.pack_service.build_graph", side_effect=fake_build_graph),
        ):
            pack = PracticePackService().create_pack_from_request(
                user_id="u1",
                session_id="s1",
                subject_id="data-structure",
                request_text="围绕栈出 1 道题",
                model_name="deepseek-v4-pro",
                persist_generated_facts=False,
            )

        self.assertEqual(calls[0]["builder"], "in_memory")
        generator = calls[0]["kwargs"]["candidate_generator"]
        self.assertIsInstance(generator, LegacyPracticeQuestionCandidateGenerator)
        self.assertEqual(generator.user_id, "u1")
        self.assertEqual(generator.subject_id, "data-structure")
        self.assertEqual(generator.original_question, "围绕栈出 1 道题")
        self.assertEqual(generator.model_name, "deepseek-v4-pro")
        graph_state = calls[1]["state"]
        self.assertEqual(graph_state["graph_type"], "question_generation")
        self.assertEqual(graph_state["source_policy"], "open_tools")
        self.assertEqual(graph_state["thread_id"], "s1")
        self.assertEqual(graph_state["notebook_id"], "data-structure")
        self.assertEqual(pack.items[0].question_id, "graph-q1")
        self.assertEqual(pack.items[0].question, "栈的访问规则是什么？")
        self.assertEqual(pack.items[0].source_name, "PracticePackService")


def _quiz_request() -> QuizRequestResolution:
    return QuizRequestResolution(
        is_quiz_request=True,
        action="generate_practice_pack",
        intent="quiz_generation",
        topic="栈",
        subject_id="data-structure",
        source="explicit_user_input",
        count=1,
        target_module="practice",
        need_clarification=False,
    )


def _graph(name: str, calls: list[str]):
    class Graph:
        def compile(self):
            return self

        def invoke(self, state):
            calls.append(name)
            return {
                "generation_status": {
                    "quality_passed": True,
                    "received_count": state["count"],
                },
                "question_items": [],
                "errors": [],
            }

    return Graph()


def _recording_graph(calls: list[dict[str, object]]):
    class Graph:
        def compile(self):
            return self

        def invoke(self, state):
            calls.append({"builder": "invoke", "state": state})
            return {
                "generation_status": {
                    "quality_passed": True,
                    "generated_count": 1,
                },
                "question_items": [
                    {
                        "id": "graph-q1",
                        "stem": "栈的访问规则是什么？",
                        "options": [
                            {"key": "A", "text": "先进先出"},
                            {"key": "B", "text": "后进先出"},
                            {"key": "C", "text": "随机访问"},
                            {"key": "D", "text": "按优先级"},
                        ],
                        "answer_key": {
                            "correct_option": "B",
                            "explanation": "栈是后进先出。",
                            "option_rationales": {"B": "正确"},
                        },
                        "primary_concept_id": "stack",
                        "difficulty": "基础",
                        "rubric": {"full_credit": "能说明 LIFO。"},
                    }
                ],
                "errors": [],
            }

    return Graph()


if __name__ == "__main__":
    unittest.main()
