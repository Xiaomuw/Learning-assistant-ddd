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

from app.application.admin.service import ROLE_DEFAULT_PERMISSIONS, admin_has_permission, get_admin_principal
from app.shared.schemas.admin import AdminPermission, AdminPrincipal, AdminUserSummary
from app.shared.schemas.contracts import AuthUserView


class AdminRolePermissionsContractTest(unittest.TestCase):
    def test_default_roles_only_reference_known_permissions(self) -> None:
        known_permissions = {permission.value for permission in AdminPermission}

        self.assertIn("super_admin", ROLE_DEFAULT_PERMISSIONS)
        self.assertIn("admin", ROLE_DEFAULT_PERMISSIONS)
        self.assertIn("support_admin", ROLE_DEFAULT_PERMISSIONS)
        for role, permissions in ROLE_DEFAULT_PERMISSIONS.items():
            with self.subTest(role=role):
                self.assertTrue(permissions)
                self.assertEqual(len(permissions), len(set(permissions)))
                self.assertTrue(set(permissions).issubset(known_permissions))

    def test_super_admin_gets_every_permission(self) -> None:
        expected = {permission.value for permission in AdminPermission}

        self.assertEqual(set(ROLE_DEFAULT_PERMISSIONS["super_admin"]), expected)

    def test_basic_default_roles_remain_read_only(self) -> None:
        read_only = {AdminPermission.ADMIN_READ.value}
        write_permissions = {permission.value for permission in AdminPermission if permission != AdminPermission.ADMIN_READ}

        for role in ["admin", "support_admin"]:
            with self.subTest(role=role):
                permissions = set(ROLE_DEFAULT_PERMISSIONS[role])
                self.assertEqual(permissions, read_only)
                self.assertTrue(permissions.isdisjoint(write_permissions))

    def test_ops_default_role_is_operational_not_identity_admin(self) -> None:
        permissions = set(ROLE_DEFAULT_PERMISSIONS["ops_admin"])

        self.assertIn(AdminPermission.ADMIN_READ.value, permissions)
        self.assertIn(AdminPermission.MODEL_CONFIG_WRITE.value, permissions)
        self.assertIn(AdminPermission.KNOWLEDGE_BASE_WRITE.value, permissions)
        self.assertIn(AdminPermission.NOTEBOOK_WRITE.value, permissions)
        self.assertIn(AdminPermission.QUESTION_WRITE.value, permissions)
        self.assertIn(AdminPermission.MASTERY_WRITE.value, permissions)
        self.assertNotIn(AdminPermission.USER_WRITE.value, permissions)
        self.assertNotIn(AdminPermission.CHAT_JOB_WRITE.value, permissions)

    def test_admin_principal_ignores_unknown_explicit_permissions(self) -> None:
        user = AuthUserView(
            id="admin-user",
            email="admin@example.com",
            display_name="管理员",
            status="active",
        )

        with patch(
            "app.application.admin.service.get_admin_role_record",
            return_value=SimpleNamespace(
                role="admin",
                permissions=[
                    AdminPermission.USER_WRITE.value,
                    "made_up:permission",
                    "*",
                    AdminPermission.ADMIN_READ.value,
                ],
                is_active=True,
            ),
        ):
            principal = get_admin_principal(user)

        self.assertIsNotNone(principal)
        self.assertEqual(
            set(principal.permissions),
            {AdminPermission.ADMIN_READ.value, AdminPermission.USER_WRITE.value},
        )

    def test_wildcard_permission_does_not_bypass_role_permission_model(self) -> None:
        principal = AdminPrincipal(
            user=AdminUserSummary(
                id="admin-user",
                email="admin@example.com",
                display_name="管理员",
                status="active",
            ),
            role="admin",
            permissions=["*"],
        )

        self.assertFalse(admin_has_permission(principal, AdminPermission.USER_WRITE))

    def test_non_list_explicit_permissions_do_not_grant_access(self) -> None:
        user = AuthUserView(
            id="admin-user",
            email="admin@example.com",
            display_name="管理员",
            status="active",
        )

        with patch(
            "app.application.admin.service.get_admin_role_record",
            return_value=SimpleNamespace(
                role="admin",
                permissions={
                    AdminPermission.USER_WRITE.value: True,
                    AdminPermission.MODEL_CONFIG_WRITE.value: True,
                },
                is_active=True,
            ),
        ):
            principal = get_admin_principal(user)

        self.assertIsNotNone(principal)
        self.assertEqual(principal.permissions, [AdminPermission.ADMIN_READ.value])
        self.assertFalse(admin_has_permission(principal, AdminPermission.USER_WRITE))
        self.assertFalse(admin_has_permission(principal, AdminPermission.MODEL_CONFIG_WRITE))

    def test_admin_principal_sanitizes_role_label_before_permissions(self) -> None:
        user = AuthUserView(
            id="admin-user",
            email="admin@example.com",
            display_name="管理员",
            status="active",
        )

        with patch(
            "app.application.admin.service.get_admin_role_record",
            return_value=SimpleNamespace(
                role="super_admin api_key=secret-token",
                permissions=[AdminPermission.ADMIN_READ.value],
                is_active=True,
            ),
        ):
            principal = get_admin_principal(user)

        self.assertIsNotNone(principal)
        self.assertEqual(principal.role, "other")
        self.assertEqual(principal.permissions, [AdminPermission.ADMIN_READ.value])
        self.assertFalse(admin_has_permission(principal, AdminPermission.USER_WRITE))
        self.assertNotIn("secret-token", str(principal.model_dump()))
        self.assertNotIn("api_key", str(principal.model_dump()))

    def test_admin_principal_sanitizes_user_summary_before_response(self) -> None:
        user = AuthUserView(
            id="admin-user api_key=secret-token",
            email="api_key-secret-token@example.com",
            display_name="secret-token 管理员",
            status="active",
        )

        with patch(
            "app.application.admin.service.get_admin_role_record",
            return_value=SimpleNamespace(
                role="admin",
                permissions=[AdminPermission.ADMIN_READ.value],
                is_active=True,
            ),
        ) as mocked_role:
            principal = get_admin_principal(user)

        self.assertIsNotNone(principal)
        mocked_role.assert_called_once_with("admin-user api_key=secret-token")
        self.assertEqual(principal.user.id, "other")
        self.assertEqual(principal.user.email, "[redacted]")
        self.assertEqual(principal.user.display_name, "[redacted]")
        self.assertEqual(principal.user.status, "active")
        self.assertNotIn("secret-token", str(principal.model_dump()))
        self.assertNotIn("api_key", str(principal.model_dump()))


if __name__ == "__main__":
    unittest.main()
