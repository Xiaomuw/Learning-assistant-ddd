"""add admin roles and audit logs

Revision ID: 0015_admin_security
Revises: 0014_chat_async_job_state
Create Date: 2026-05-30
"""

from __future__ import annotations

from collections.abc import Sequence

from alembic import op
import sqlalchemy as sa


revision: str = "0015_admin_security"
down_revision: str | None = "0014_chat_async_job_state"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


JSON_TYPE = sa.JSON()


def upgrade() -> None:
    existing_tables = _tables()
    if "admin_roles" not in existing_tables:
        op.create_table(
            "admin_roles",
            sa.Column("user_id", sa.String(100), primary_key=True),
            sa.Column("role", sa.String(50), nullable=False),
            sa.Column("permissions", JSON_TYPE, nullable=False),
            sa.Column("is_active", sa.Boolean(), nullable=False),
            sa.Column("granted_by", sa.String(100), nullable=False, server_default=""),
            sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
            sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        )
    _create_index("idx_admin_roles_active_role", "admin_roles", ["is_active", "role"])

    existing_tables = _tables()
    if "admin_audit_logs" not in existing_tables:
        op.create_table(
            "admin_audit_logs",
            sa.Column("id", sa.String(100), primary_key=True),
            sa.Column("actor_user_id", sa.String(100), nullable=False),
            sa.Column("action", sa.String(120), nullable=False),
            sa.Column("target_type", sa.String(80), nullable=False),
            sa.Column("target_id", sa.String(160), nullable=False),
            sa.Column("payload_json", JSON_TYPE, nullable=False),
            sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        )
    _create_index("idx_admin_audit_logs_actor_created", "admin_audit_logs", ["actor_user_id", "created_at"])
    _create_index("idx_admin_audit_logs_target", "admin_audit_logs", ["target_type", "target_id"])
    _create_index("idx_admin_audit_logs_action", "admin_audit_logs", ["action"])


def downgrade() -> None:
    _drop_index_if_exists("idx_admin_audit_logs_action", "admin_audit_logs")
    _drop_index_if_exists("idx_admin_audit_logs_target", "admin_audit_logs")
    _drop_index_if_exists("idx_admin_audit_logs_actor_created", "admin_audit_logs")
    _drop_index_if_exists("idx_admin_roles_active_role", "admin_roles")
    if "admin_audit_logs" in _tables():
        op.drop_table("admin_audit_logs")
    if "admin_roles" in _tables():
        op.drop_table("admin_roles")


def _tables() -> set[str]:
    return set(sa.inspect(op.get_bind()).get_table_names())


def _create_index(name: str, table_name: str, columns: list[str]) -> None:
    inspector = sa.inspect(op.get_bind())
    if table_name not in set(inspector.get_table_names()):
        return
    existing = {item["name"] for item in inspector.get_indexes(table_name)}
    if name in existing:
        return
    op.create_index(name, table_name, columns)


def _drop_index_if_exists(name: str, table_name: str) -> None:
    inspector = sa.inspect(op.get_bind())
    if table_name not in set(inspector.get_table_names()):
        return
    existing = {item["name"] for item in inspector.get_indexes(table_name)}
    if name not in existing:
        return
    op.drop_index(name, table_name=table_name)
