from __future__ import annotations

import ast
import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
APP_ROOT = BACKEND_ROOT / "app"

ADMIN_APPLICATION_DIR = APP_ROOT / "application" / "admin"
ADMIN_INTERFACE_DIR = APP_ROOT / "interfaces" / "api" / "admin"
ADMIN_SCHEMA_FILE = APP_ROOT / "shared" / "schemas" / "admin.py"

FORBIDDEN_DIRECT_DB_MARKERS = (
    "from app.infrastructure.db.database import",
    "import app.infrastructure.db.database",
    "from app.infrastructure.db.models import",
    "import app.infrastructure.db.models",
    "from sqlalchemy",
    "import sqlalchemy",
    "session_scope(",
    ".execute(",
    " text(",
    "select(",
    "insert(",
    "update(",
)


def _python_files() -> list[Path]:
    return [
        *sorted(ADMIN_APPLICATION_DIR.rglob("*.py")),
        *sorted(ADMIN_INTERFACE_DIR.rglob("*.py")),
        ADMIN_SCHEMA_FILE,
    ]


def _imported_modules(path: Path) -> set[str]:
    tree = ast.parse(path.read_text(encoding="utf-8"))
    modules: set[str] = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            modules.update(alias.name for alias in node.names)
        elif isinstance(node, ast.ImportFrom) and node.module:
            modules.add(node.module)
    return modules


class AdminLayerBoundaryTest(unittest.TestCase):
    def test_admin_application_and_interface_do_not_directly_use_db_primitives(self) -> None:
        for path in _python_files():
            source = path.read_text(encoding="utf-8")
            relative = path.relative_to(BACKEND_ROOT)
            for marker in FORBIDDEN_DIRECT_DB_MARKERS:
                self.assertNotIn(marker, source, f"{relative} must not use direct DB primitive {marker!r}")

    def test_admin_interface_only_depends_on_application_interfaces_and_shared_modules(self) -> None:
        for path in ADMIN_INTERFACE_DIR.rglob("*.py"):
            modules = _imported_modules(path)
            relative = path.relative_to(BACKEND_ROOT)
            forbidden = sorted(
                module
                for module in modules
                if module.startswith(("app.infrastructure", "app.domains", "app.services", "app.persistence"))
            )
            self.assertEqual(forbidden, [], f"{relative} should not bypass application layer: {forbidden}")

    def test_admin_interface_only_uses_admin_application_or_shared_application_errors(self) -> None:
        allowed_application_modules = {
            "app.application.admin.service",
            "app.application.errors",
        }
        for path in ADMIN_INTERFACE_DIR.rglob("*.py"):
            modules = _imported_modules(path)
            relative = path.relative_to(BACKEND_ROOT)
            forbidden = sorted(
                module
                for module in modules
                if module.startswith("app.application.")
                and module not in allowed_application_modules
            )
            self.assertEqual(
                forbidden,
                [],
                f"{relative} should route admin behavior through application.admin: {forbidden}",
            )

    def test_admin_application_does_not_import_http_interface_layer(self) -> None:
        for path in ADMIN_APPLICATION_DIR.rglob("*.py"):
            modules = _imported_modules(path)
            relative = path.relative_to(BACKEND_ROOT)
            forbidden = sorted(module for module in modules if module.startswith("app.interfaces"))
            self.assertEqual(forbidden, [], f"{relative} should not depend on interface layer: {forbidden}")

    def test_admin_application_routes_model_runtime_access_through_model_config_application(self) -> None:
        for path in ADMIN_APPLICATION_DIR.rglob("*.py"):
            modules = _imported_modules(path)
            relative = path.relative_to(BACKEND_ROOT)
            forbidden = sorted(
                module
                for module in modules
                if module.startswith("app.infrastructure.llm")
                or module == "app.services.runtime_models"
            )
            self.assertEqual(
                forbidden,
                [],
                f"{relative} should use app.application.model_config.service for model runtime access: {forbidden}",
            )


if __name__ == "__main__":
    unittest.main()
