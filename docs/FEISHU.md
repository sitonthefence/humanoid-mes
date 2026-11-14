# 飞书多维表格接入

## 配置应用与文档权限

1. 在 [飞书开发者后台](https://open.feishu.cn/app) 创建企业自建应用，保存 App ID 和 App Secret。
2. 为应用申请多维表格数据表的创建/读取、字段的创建/读取、记录的读取/新增权限，以及云文档素材的上传/下载权限。可使用「查看、评论、编辑和管理多维表格」权限覆盖相关多维表格操作；具体可选权限以各接口页面的权限配置为准。提交应用版本并完成租户所需的审核/发布。
3. 新建专供 MES 的多维表格，在文档的「添加文档应用」处添加此应用并授予编辑/管理所需权限。只开通 API 权限不会自动获得已有表格的访问权限。若启用高级权限，确保应用能管理 MES 表和读取/下载全部附件。
4. 对于 `https://xxx.feishu.cn/base/Abc123...?table=tbl...`，配置 `FEISHU_BITABLE_APP_TOKEN=Abc123...`。`tbl...` 是数据表 ID，不是 app_token。知识库 `/wiki/` 链接需先通过知识库节点接口取得 `obj_type=bitable` 的 `obj_token`，或使用普通 `/base/` 新表。

## 环境变量

执行 `node scripts/init-env.mjs` 后在 `.env` 填写。现有 `.env` 会保留原密码，并追加缺少的飞书配置项。

| 变量 | 必填 / 默认值 | 用途 |
|---|---|---|
| FEISHU_APP_ID | 必填 | 企业自建应用 App ID |
| FEISHU_APP_SECRET | 必填 | 应用 Secret，仅后端使用 |
| FEISHU_BITABLE_APP_TOKEN | 必填 | 目标多维表格 app_token |
| FEISHU_TABLE_PREFIX | `mes_` | MES 创建的数据表名前缀；同一前缀仅一个 API 实例 |
| FEISHU_AUTO_CREATE_TABLES | `true` | 自动创建所需数据表、补充缺少的字段；类型冲突时停止 |
| FEISHU_BASE_URL | `https://open.feishu.cn` | 飞书开放平台根地址，通常无需修改 |
| FEISHU_TIMEOUT_SECONDS | `30` | 单次后端飞书请求超时，1–120 秒 |
| JWT_SECRET | 初始化脚本随机生成 | MES JWT 签名密钥，至少32字节 |
| ADMIN_INITIAL_PASSWORD | 初始化脚本随机生成 | 空账号表的首个管理员密码，至少12字符且最多72字节 |
| DEMO_DATA | `false` | 启动时幂等补齐明确标记的演示业务数据（3套产品、工单、整机、组件及1条返修履历） |

配置文件中的值不需要加引号。系统环境变量优先于 `.env`。Docker Compose 将凭据注入 API 容器，本地 `mvn spring-boot:run` 读取项目根目录 `.env`。不要将飞书凭据写入前端 `VITE_*` 或提交版本控制。

首次启动会创建 23 张表。默认前缀下包括 `mes_app_user`、`mes_bom_version`、`mes_bom_slot`、`mes_test_spec`、`mes_software_spec`、`mes_inspection_spec`、`mes_work_order`、`mes_work_order_sn`、`mes_repair_order`、`mes_robot`、`mes_component_material`、`mes_component`、`mes_assembly`、`mes_repair_part`、`mes_config_record`、`mes_test_run`、`mes_inspection_run`、`mes_defect`、`mes_release_record`、`mes_attachment`、`mes_audit_log`、`mes_erp_outbox`、`mes_commit`。表格原有的默认空数据表会保留。

将 `DEMO_DATA` 设为 `true` 后，每次 API 启动都会按固定 `DEMO-` 编号补齐缺少的演示记录，已存在记录不会重复创建或覆盖。整机 `DEMO-R001` 包含一条已完成的左膝换件返修履历，可查看换出/换入批次、时间及执行人。可在已有环境中启用；演示记录会写入当前配置的飞书表格，生产表格请保持 `DEMO_DATA=false`。

## 存储与操作约定

`BitableSchema.java` 是当前字段定义来源。BOM、工单、整机和组件等通过数值业务 ID 关联，保留现有前端响应结构。测试数值使用文本存储并由 BigDecimal 解析；时间使用 UTC 文本；附件表使用真实附件字段及 file_token。

为避免跨表部分写入影响放行、装配和审计，更新时追加一份完整记录版本，包含 `_mes_key` 和 `_mes_tx`；业务 ID 不变。写完后在提交表新增事务标记。MES 选取已提交的最新版本，不直接将飞书中的所有物理行当成业务对象。失败的写入可能留下无提交标记的版本或未关联素材，但不会改变 MES 业务状态。勿手工编辑/删除这些技术数据，也不要用飞书原始行数统计整机数量。

API 仅支持单实例写入；进程内锁不能协调多个容器或绕过 MES 的飞书直接写入。当前每次业务操作读取提交列表与相关表的全部分页，数据与历史版本增多后响应会变慢并消耗 API 配额。此实现用于小规模试制；需更大容量或高并发时应先设计归档和查询索引。

## 常见问题

- 缺少凭据：填写三项飞书变量后重新启动 API；本地检查工作目录是否为 `backend` 或项目根目录。
- 启动鉴权失败：核对企业自建应用的 App ID、Secret、应用发布和可用范围。
- 返回 502：错误消息包含飞书错误码，检查 API 权限、文档应用授权、表格 token、配额及网络。响应不会暴露飞书 Secret 或原始数据。
- 建表中断：重新启动会识别已存在的表并补齐字段，不会删除原表。字段同名但类型不兼容时需恢复正确的定义。
- 操作超时：提交标记可能已经写入，先刷新确认状态。测试重传使用相同 eventId；业务编号重复会返回 409。
- 附件失败：确认素材上传/下载权限、表格授权及高级权限；文件需非空且不超过 10MB。
- 旧数据：新版本不会自动读取 MySQL；请保留旧备份，按新字段另行迁移。当前备份恢复脚本处理 `mes-feishu-v1` JSON，拒绝 SQL 文件和已存在的目标表。

接口实现参照飞书官方文档：[获取 tenant_access_token](https://open.feishu.cn/document/server-docs/authentication-management/access-token/tenant_access_token_internal)、[创建数据表](https://open.feishu.cn/document/server-docs/docs/bitable-v1/app-table/create)、[列出记录](https://open.feishu.cn/document/server-docs/docs/bitable-v1/app-table-record/list)、[批量新增记录](https://open.feishu.cn/document/server-docs/docs/bitable-v1/app-table-record/batch_create)、[新增记录与幂等键](https://open.feishu.cn/document/server-docs/docs/bitable-v1/app-table-record/create)、[上传素材](https://open.feishu.cn/document/server-docs/docs/drive-v1/media/upload_all)、[权限与常见问题](https://open.feishu.cn/document/docs/bitable-v1/faq)。
