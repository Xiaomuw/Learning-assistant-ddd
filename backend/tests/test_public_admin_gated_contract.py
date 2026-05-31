from __future__ import annotations

import re
import unittest
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]
PUBLIC_CONTRACT = PROJECT_ROOT / "contracts" / "public-api.openapi.yaml"
TS_RUNTIME = PROJECT_ROOT / "contracts" / "generated" / "typescript" / "runtime.ts"
JS_RUNTIME = PROJECT_ROOT / "contracts" / "generated" / "typescript" / "runtime.js"
PY_RUNTIME = PROJECT_ROOT / "contracts" / "generated" / "python" / "runtime.py"

ADMIN_GATED_PUBLIC_OPERATION_IDS = {
    "createSubject",
    "updateSubject",
    "deleteSubject",
    "createNotebook",
    "updateNotebook",
    "deleteNotebook",
    "generateNotebookKnowledgeBase",
    "generateSubjectKnowledgeBase",
    "updateModelSettings",
}


def _operation_block(text: str, operation_id: str) -> str:
    lines = text.splitlines()
    operation_line = f"      operationId: {operation_id}"
    try:
        operation_index = lines.index(operation_line)
    except ValueError as exc:
        raise AssertionError(f"operationId {operation_id!r} not found") from exc

    start = operation_index
    while start >= 0 and not re.match(r"^    (get|post|put|patch|delete):$", lines[start]):
        start -= 1
    if start < 0:
        raise AssertionError(f"method block for operationId {operation_id!r} not found")

    end = operation_index + 1
    while end < len(lines):
        if re.match(r"^    (get|post|put|patch|delete):$", lines[end]) or re.match(r"^  /", lines[end]):
            break
        end += 1
    return "\n".join(lines[start:end])


def _generated_runtime_operation_line(text: str, operation_id: str, *, python: bool = False) -> str:
    marker = f"'{operation_id}': {{'method':" if python else f"{operation_id}: {{ method:"
    for line in text.splitlines():
        if marker in line:
            return line
    raise AssertionError(f"generated runtime operation {operation_id!r} not found")


class PublicAdminGatedContractTest(unittest.TestCase):
    def test_public_contract_marks_admin_gated_legacy_write_operations(self) -> None:
        text = PUBLIC_CONTRACT.read_text(encoding="utf-8")

        for operation_id in sorted(ADMIN_GATED_PUBLIC_OPERATION_IDS):
            with self.subTest(operation_id=operation_id):
                block = _operation_block(text, operation_id)
                self.assertIn("deprecated: true", block)
                self.assertIn("x-admin-gated: true", block)
                self.assertIn("Admin-gated", block)
                self.assertIn('        "403":', block)

    def test_generated_public_runtime_preserves_admin_gated_metadata(self) -> None:
        ts_text = TS_RUNTIME.read_text(encoding="utf-8")
        js_text = JS_RUNTIME.read_text(encoding="utf-8")
        py_text = PY_RUNTIME.read_text(encoding="utf-8")

        for operation_id in sorted(ADMIN_GATED_PUBLIC_OPERATION_IDS):
            with self.subTest(operation_id=operation_id):
                for runtime_text, is_python in ((ts_text, False), (js_text, False), (py_text, True)):
                    line = _generated_runtime_operation_line(runtime_text, operation_id, python=is_python)
                    if is_python:
                        self.assertIn("'deprecated': True", line)
                        self.assertIn("'admin_gated': True", line)
                    else:
                        self.assertIn("deprecated: true", line)
                        self.assertIn("adminGated: true", line)

        for runtime_text, is_python in ((ts_text, False), (js_text, False), (py_text, True)):
            line = _generated_runtime_operation_line(runtime_text, "listSubjects", python=is_python)
            if is_python:
                self.assertIn("'deprecated': False", line)
                self.assertIn("'admin_gated': False", line)
            else:
                self.assertIn("deprecated: false", line)
                self.assertIn("adminGated: false", line)


if __name__ == "__main__":
    unittest.main()
