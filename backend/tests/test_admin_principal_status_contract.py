from __future__ import annotations

import os
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

BACKEND_ROOT = Path(__file__).resolve().parents[1]
if str(BACKEND_ROOT) not in sys.path:
    sys.path.insert(0, str(BACKEND_ROOT))

os.environ.setdefault(
    "DATABASE_URL",
    "postgresql+psycopg://test:test@127.0.0.1:5432/__tests_only__",
)

from app.application.admin.service import get_admin_principal
from app.shared.schemas.contracts import AuthUserView


class AdminPrincipalStatusContractTest(unittest.TestCase):
    def test_disabled_admin_user_cannot_get_admin_principal(self) -> None:
        user = AuthUserView(
            id="admin-user",
            email="admin@example.com",
            display_name="管理员",
            status="disabled",
        )

        with patch(
            "app.application.admin.service.get_admin_role_record",
            return_value=SimpleNamespace(role="super_admin", permissions=["admin:read"], is_active=True),
        ):
            principal = get_admin_principal(user)

        self.assertIsNone(principal)


if __name__ == "__main__":
    unittest.main()
