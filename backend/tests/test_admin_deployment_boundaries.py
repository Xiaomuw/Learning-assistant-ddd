from __future__ import annotations

import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
PROJECT_ROOT = BACKEND_ROOT.parent


class AdminDeploymentBoundariesTest(unittest.TestCase):
    def test_admin_backend_stays_inside_existing_backend_service(self) -> None:
        self.assertTrue((BACKEND_ROOT / "app" / "interfaces" / "api" / "admin").is_dir())
        self.assertTrue((BACKEND_ROOT / "app" / "application" / "admin").is_dir())
        self.assertTrue((BACKEND_ROOT / "app" / "shared" / "schemas" / "admin.py").is_file())
        self.assertTrue((BACKEND_ROOT / "app" / "infrastructure" / "db" / "repositories" / "admin_roles.py").is_file())
        self.assertTrue((BACKEND_ROOT / "app" / "infrastructure" / "db" / "repositories" / "admin_audit_logs.py").is_file())

        forbidden_backend_roots = [
            PROJECT_ROOT / "admin-service",
            PROJECT_ROOT / "backend-admin",
            PROJECT_ROOT / "services" / "admin-service",
        ]
        for path in forbidden_backend_roots:
            self.assertFalse(path.exists(), f"Admin must stay inside existing backend for now: {path}")

    def test_admin_frontend_stays_inside_existing_frontend_app_for_now(self) -> None:
        self.assertTrue((PROJECT_ROOT / "frontend" / "app" / "admin").is_dir())
        self.assertFalse(
            (PROJECT_ROOT / "frontend-admin").exists(),
            "Do not split frontend-admin until admin UI complexity requires independent deployment.",
        )

    def test_admin_contract_is_private_and_separate_from_public_contract(self) -> None:
        self.assertTrue((PROJECT_ROOT / "contracts" / "admin-api.openapi.yaml").is_file())
        self.assertTrue((PROJECT_ROOT / "contracts" / "public-api.openapi.yaml").is_file())


if __name__ == "__main__":
    unittest.main()

