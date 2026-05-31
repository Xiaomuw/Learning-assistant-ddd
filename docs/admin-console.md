# 管理员后台架构说明

管理员后台是现有 Learning Assistant 后端的一组独立管理模块，不是新的业务域，也不是独立部署的
`admin-service`。它通过 `/api/admin/*` 暴露管理能力，并遵守现有分层边界。

## 后端模块位置

- API 层：`backend/app/interfaces/api/admin/`
- Application 层：`backend/app/application/admin/`
- Admin schema：`backend/app/shared/schemas/admin.py`
- Admin redaction：`backend/app/shared/admin_redaction.py`
- Admin role 仓储：`backend/app/infrastructure/db/repositories/admin_roles.py`
- Admin audit 仓储：`backend/app/infrastructure/db/repositories/admin_audit_logs.py`

admin API 统一挂载到 `/api/admin/*`，并且路由设置为 `include_in_schema=False`。公开 H5/小程序
contract 继续使用 `contracts/public-api.openapi.yaml`，admin contract 单独维护在
`contracts/admin-api.openapi.yaml`。公开合同生成物 `contracts/generated/typescript/` 和
`contracts/generated/python/` 也必须保持 admin-free，不能包含 `/admin/*` 路径或 admin DTO。

## 权限模型

管理员权限由 `admin_roles` 表驱动，`require_admin` 和 `require_admin_permission` 负责接口保护。

- `super_admin`：拥有全部 `AdminPermission`
- `admin`：只读，默认只有 `admin:read`
- `support_admin`：只读，默认只有 `admin:read`
- `ops_admin`：运维类写权限，不默认拥有 `user:write` 或 `chat_job:write`

用户必须同时满足两个条件才能成为 admin principal：

- 当前登录用户状态为 `active`
- `admin_roles` 中存在 active role

## 写操作边界

admin 层不能直接绕过 application/domain/service 边界写业务表。写操作必须调用已有业务
application service：

- 用户禁用/启用、refresh token 撤销：调用 auth/identity application service
- chat job 重试：调用 chat application service
- notebook 知识库重建：调用 notebooks/ingest/knowledge_base 相关 application service
- 题目导入/下架：调用 practice application service
- mastery 重新评估：调用 mastery application service
- 模型设置：调用 model_config/settings 相关能力

所有管理员写操作必须调用 `record_admin_audit_event`，写入 `admin_audit_logs`，并记录 actor、
action、target、redacted payload 和时间。

历史 public 合同中仍保留的高危 mutation（例如 `updateModelSettings`、notebook/subject
create/update/delete/generate）只能作为兼容入口存在，必须标记 admin-gated/deprecated。普通 H5/小程序
UI、smoke 或 cutover 脚本不得把这些 legacy public mutation 当成功路径调用。

legacy public 高危写路由如需继续保留，必须先经过 `require_admin_permission`，再委托
`backend/app/application/admin/` 中已审计的 admin service 写函数。普通 API 模块不能直接调用
`record_admin_audit_event`，也不能直连底层业务写 service 来绕过 admin application façade。

`admin_audit_logs` 仓储写入前也会防御性复用共享 redaction。application service 负责按正常路径审计，
repository 负责兜底，避免误绕过 `record_admin_audit_event` 时把敏感 payload 原样落库。

新增 `POST /api/admin/*` 路由时，必须同时满足三件事：使用具体 `*_write_admin` 权限依赖、调用
已列入审计契约的 admin service 写函数、并在私有 admin contract 中保持 `POST` 方法语义。不要在
admin router 里直接拼写业务写入逻辑，也不要让写路由只依赖 `admin:read`。

## 敏感信息边界

admin 后台只能查看安全摘要，不得泄露：

- API key 或模型密钥
- refresh/access token
- 原始 `reasoning_content`
- 原始 tool input
- 普通 QA 上下文中的 tool traces

审计 payload 和只读详情都必须经过脱敏；前端只展示摘要，不渲染完整 audit payload。敏感 key 名
同样视为可能泄露结构信息，必须折叠为 `[redacted_key]`，不能只替换敏感 value。

admin 脱敏策略统一复用 `backend/app/shared/admin_redaction.py`。不要在 admin application service、
chat job repository、graph/tool run repository 中重新维护本地敏感 key 列表，避免审计日志、chat job
详情和 graph/tool run 摘要的脱敏规则漂移。

`backend/app/shared/admin_redaction.py` 虽位于 shared 目录，但语义上是 admin-only 边界，只允许 admin
application/repository 路径导入。普通 chat、QA graph、notebook 或 public API 路径不应复用它处理业务上下文，
避免 admin 后台的脱敏策略反向污染普通用户请求处理。

敏感 key 判断应按 token/短语匹配，避免粗暴 substring 误伤正常字段。例如 `api_key`、`access_key`、
`modelKey` 必须折叠，但 `monkey`、`keyboard_layout`、`turkey_count` 不应仅因为包含 `key` 子串而被折叠。

admin read repository 可以读取原始 payload/result/error/summary 字段来计算布尔标记、字符数或安全 key
摘要，但不能把 raw payload、raw result、raw error、raw tool input/output 或 raw graph summaries 直接放进
admin DTO。

## 前端位置

短期 admin UI 位于 `frontend/app/admin/`，复用现有 frontend 工程。当前不拆 `frontend-admin/`。
如果后台复杂度上升并明确需要独立部署，再通过显式架构变更拆分。

前端 admin API 封装是手写 `/admin/*` 请求，不接入 public generated contract，并由静态测试确认
前端使用的 admin 路径都存在于 `contracts/admin-api.openapi.yaml`。

## 关键护栏测试

管理员后台的核心边界由以下测试保护：

- `make check-admin-console`：自动发现并运行 `backend/tests/test_admin*.py`，再聚合前端后台静态契约和 public/admin 边界 validator
- `test_admin_routes_auth_guard.py`：匿名用户和非 admin 登录用户不能访问 `/api/admin/*`
- `test_admin_route_permissions_contract.py`：每个 admin 路由必须挂载预期权限依赖
- `test_admin_role_permissions_contract.py`：默认角色权限矩阵不能漂移
- `test_admin_write_audit_contract.py`：admin 写操作必须审计，高危 public 写接口也必须 admin-gated
- `test_admin_route_permissions_contract.py`：admin 写路由必须使用具体 `*_write_admin` 权限依赖
- `test_admin_audit_redaction_contract.py`：审计 payload 必须递归脱敏
- `test_admin_audit_logs_repository.py`：audit repository 写入前也必须防御性脱敏
- `test_admin_redaction_shared_contract.py`：共享 admin redaction 规则覆盖语义载荷 key 和错误正文
- `test_admin_redaction_usage_contract.py`：admin 审计、chat job、graph/tool run 路径必须复用共享脱敏模块
- `test_admin_repository_payload_boundary_contract.py`：admin repository 不能把 raw payload/result/error/summary 直接返回
- `test_admin_api_contract.py`：admin contract 独立维护，且和 FastAPI admin router 路径对齐
- `test_admin_layer_boundaries.py`：admin application/interface 不直接使用 DB primitive 或跨层依赖
- `test_admin_deployment_boundaries.py`：admin 不拆成独立 backend service，前端仍在 `frontend/app/admin/`
