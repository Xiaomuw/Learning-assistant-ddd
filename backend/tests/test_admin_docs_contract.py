from __future__ import annotations

import unittest
from pathlib import Path

BACKEND_ROOT = Path(__file__).resolve().parents[1]
PROJECT_ROOT = BACKEND_ROOT.parent
README_DOC = PROJECT_ROOT / "README.md"
ADMIN_DOC = PROJECT_ROOT / "docs" / "admin-console.md"
BACKEND_MAP_DOC = PROJECT_ROOT / "docs" / "backend-map.md"
PROJECT_STATUS_DOC = PROJECT_ROOT / "docs" / "project-current-status.md"


class AdminDocsContractTest(unittest.TestCase):
    def test_admin_architecture_doc_exists_and_names_required_boundaries(self) -> None:
        text = ADMIN_DOC.read_text(encoding="utf-8")

        for expected in [
            "backend/app/interfaces/api/admin/",
            "backend/app/application/admin/",
            "backend/app/shared/schemas/admin.py",
            "backend/app/shared/admin_redaction.py",
            "backend/app/infrastructure/db/repositories/admin_roles.py",
            "backend/app/infrastructure/db/repositories/admin_audit_logs.py",
            "/api/admin/*",
            "contracts/admin-api.openapi.yaml",
            "contracts/generated/typescript/",
            "contracts/generated/python/",
            "admin-free",
            "include_in_schema=False",
            "frontend/app/admin/",
        ]:
            with self.subTest(expected=expected):
                self.assertIn(expected, text)

    def test_admin_architecture_doc_records_non_negotiable_safety_rules(self) -> None:
        text = ADMIN_DOC.read_text(encoding="utf-8")

        for expected in [
            "不是新的业务域",
            "不是独立部署",
            "不能直接绕过 application/domain/service 边界写业务表",
            "所有管理员写操作必须调用 `record_admin_audit_event`",
            "legacy public 高危写路由",
            "必须标记 admin-gated/deprecated",
            "不得把这些 legacy public mutation 当成功路径调用",
            "不能直接调用",
            "不能直连底层业务写 service",
            "repository 负责兜底",
            "避免误绕过 `record_admin_audit_event`",
            "新增 `POST /api/admin/*` 路由",
            "具体 `*_write_admin` 权限依赖",
            "已列入审计契约的 admin service 写函数",
            "不要让写路由只依赖 `admin:read`",
            "redacted payload",
            "不得泄露",
            "原始 `reasoning_content`",
            "原始 tool input",
            "敏感 key 名",
            "`[redacted_key]`",
            "不能只替换敏感 value",
            "不能把 raw payload",
            "raw result",
            "raw error",
            "raw tool input/output",
            "统一复用 `backend/app/shared/admin_redaction.py`",
            "语义上是 admin-only 边界",
            "普通 chat、QA graph、notebook 或 public API 路径不应复用",
            "避免 admin 后台的脱敏策略反向污染普通用户请求处理",
            "按 token/短语匹配",
            "`api_key`、`access_key`",
            "`monkey`、`keyboard_layout`",
            "不应仅因为包含 `key` 子串而被折叠",
            "不要在 admin application service",
            "不能包含 `/admin/*` 路径或 admin DTO",
            "不接入 public generated contract",
        ]:
            with self.subTest(expected=expected):
                self.assertIn(expected, text)

    def test_admin_architecture_doc_lists_guardrail_tests(self) -> None:
        text = ADMIN_DOC.read_text(encoding="utf-8")

        for expected in [
            "make check-admin-console",
            "backend/tests/test_admin*.py",
            "test_admin_routes_auth_guard.py",
            "test_admin_route_permissions_contract.py",
            "test_admin_role_permissions_contract.py",
            "test_admin_write_audit_contract.py",
            "test_admin_audit_redaction_contract.py",
            "test_admin_audit_logs_repository.py",
            "test_admin_redaction_shared_contract.py",
            "test_admin_redaction_usage_contract.py",
            "test_admin_repository_payload_boundary_contract.py",
            "test_admin_api_contract.py",
            "test_admin_layer_boundaries.py",
            "test_admin_deployment_boundaries.py",
        ]:
            with self.subTest(expected=expected):
                self.assertIn(expected, text)

    def test_readme_names_admin_console_check_entrypoint(self) -> None:
        text = README_DOC.read_text(encoding="utf-8")

        for expected in [
            "make check-admin-console",
            "legacy public 高危写入口",
            "admin console",
        ]:
            with self.subTest(expected=expected):
                self.assertIn(expected, text)

    def test_current_handoff_docs_name_admin_console_boundaries(self) -> None:
        docs = {
            "backend-map.md": BACKEND_MAP_DOC.read_text(encoding="utf-8"),
            "project-current-status.md": PROJECT_STATUS_DOC.read_text(encoding="utf-8"),
        }

        for doc_name, text in docs.items():
            for expected in [
                "backend/app/interfaces/api/admin/",
                "backend/app/application/admin/",
                "/api/admin/*",
                "admin_roles",
                "admin_audit_logs",
                "contracts/admin-api.openapi.yaml",
                "legacy public 高危",
                "admin-gated/deprecated",
            ]:
                with self.subTest(doc=doc_name, expected=expected):
                    self.assertIn(expected, text)


if __name__ == "__main__":
    unittest.main()
