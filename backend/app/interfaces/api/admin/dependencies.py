from __future__ import annotations

from collections.abc import Callable

from fastapi import Depends, HTTPException, status

from app.application.admin.service import admin_has_permission, get_admin_principal
from app.interfaces.auth.dependencies import AuthenticatedUser, require_current_user
from app.shared.schemas.admin import AdminPermission, AdminPrincipal


def require_admin(
    current_user: AuthenticatedUser = Depends(require_current_user),
) -> AdminPrincipal:
    principal = get_admin_principal(current_user)
    if principal is None:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="需要管理员权限",
        )
    return principal


def require_admin_permission(permission: AdminPermission | str) -> Callable[[AdminPrincipal], AdminPrincipal]:
    def dependency(principal: AdminPrincipal = Depends(require_admin)) -> AdminPrincipal:
        if not admin_has_permission(principal, permission):
            value = permission.value if isinstance(permission, AdminPermission) else str(permission)
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=f"缺少管理员权限: {value}",
            )
        return principal

    return dependency
