from __future__ import annotations

import ast
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
MODEL_CONFIG_API = BACKEND_ROOT / "app" / "interfaces" / "api" / "model_config.py"


def _imported_modules(path: Path) -> set[str]:
    tree = ast.parse(path.read_text(encoding="utf-8"))
    modules: set[str] = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            modules.update(alias.name for alias in node.names)
        elif isinstance(node, ast.ImportFrom) and node.module:
            modules.add(node.module)
    return modules


class ModelConfigLayerBoundaryTest(unittest.TestCase):
    def test_model_config_api_routes_runtime_model_access_through_application_service(self) -> None:
        modules = _imported_modules(MODEL_CONFIG_API)
        forbidden = sorted(
            module
            for module in modules
            if module.startswith("app.infrastructure.llm")
            or module == "app.services.runtime_models"
        )

        self.assertEqual(
            forbidden,
            [],
            "model_config API should route model runtime access through app.application.model_config.service",
        )


if __name__ == "__main__":
    unittest.main()
