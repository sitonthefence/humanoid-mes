# MySQL 接入说明

MES 使用 MySQL 8.0 或更高版本作为唯一持久化存储。应用启动时由 Spring SQL 初始化执行 `backend/src/main/resources/schema.sql`。

## 外部 MySQL 配置

Compose 只启动 API 和前端，不会创建、启动或持久化 MySQL。请先在已有的 MySQL 8 实例中创建数据库和应用用户，并授予应用用户该数据库所需的权限。容器中的 API 必须能够通过网络访问 MySQL；MySQL 不能只监听 `127.0.0.1`。

| 变量 | 默认值 | 说明 |
|---|---|---|
| `MYSQL_HOST` | `host.docker.internal` | Docker 部署时 MySQL 的主机名或 IP；如果 MySQL 与 Docker 在同一台电脑，此名称可访问宿主机 |
| `MYSQL_PORT` | `3306` | MySQL 端口 |
| `MYSQL_URL` | `jdbc:mysql://localhost:3306/mes?...` | 本地直接运行 API 时使用的 JDBC 连接串 |
| `MYSQL_DATABASE` | `mes` | 已存在的数据库名称 |
| `MYSQL_USER` | `mes` | 应用数据库用户 |
| `MYSQL_PASSWORD` | 无 | 应用数据库密码 |
| `MYSQL_POOL_SIZE` | `10` | Hikari 最大连接数 |

`.env` 中的 `MYSQL_HOST` 应填写容器可访问的数据库地址。若 Docker Desktop 与 MySQL 在同一台 Windows 电脑，可使用 `host.docker.internal`，也可填写该电脑可达的 IP；其他服务器则填写其主机名或 IP。请按需配置 MySQL 监听地址、防火墙和数据库账号的来源访问权限。生产环境应通过 Docker secret、编排平台 secret 或受限权限的环境文件注入密码，不要提交 `.env`。

## 飞书物料同步

BOM 物料目录从飞书多维表格的“有效物料”视图同步到 MySQL 的 `material_master`，按“物料编码”精确查找，并读取“物料名称”和“规格型号”。配置 `FEISHU_APP_ID`、`FEISHU_APP_SECRET`、`FEISHU_TABLE_ID`、`FEISHU_VIEW_ID`，并将 `FEISHU_SYNC_ENABLED` 设为 `true`。如使用 `/wiki/<节点token>` 链接，把节点 token 配置到 `FEISHU_WIKI_NODE_TOKEN`；如果已有多维表格 app token，则可改用 `FEISHU_BITABLE_APP_TOKEN`。同步采用整批读取后事务更新；空视图、重复编码或飞书接口错误不会清空现有缓存。

应用需要有读取知识库节点权限（使用 wiki token 时）和多维表格只读权限，并获得对应文档资源授权。配置的视图限定“有效物料”范围；未在缓存中找到或已失效的编码会被拒绝，避免将无效物料写入 BOM。同步间隔通过 `FEISHU_SYNC_INTERVAL_MS` 设置，默认 900000 毫秒（15 分钟）。为兼容已有数据库，首次升级时应用会为 `bom_slot` 添加 `material_spec` 列；运行账号需有对应的 ALTER 权限。

## 事务和附件

`@Transactional` 使用 `DataSourceTransactionManager`，同一业务操作中的 BOM、整机、装配、审计和 ERP 事件会在一个 MySQL 事务中提交或回滚。查询通过 `MySqlStore` 使用参数化 SQL，表名和字段名来自代码内的白名单。

附件元数据和字节内容保存于 `attachment.file`（`LONGBLOB`），下载时校验大小和 SHA-256。单文件大小仍限制为 10 MB。

## 备份和恢复

停止 API 写入后，在可访问 MySQL 的主机上执行一致性备份：

```sh
set -a; . ./.env; set +a
docker compose stop api
mysqldump -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" -p --single-transaction --routines --events "$MYSQL_DATABASE" > backups/mes-$(date +%Y%m%d-%H%M%S).sql
docker compose start api
```

恢复前停止 API，并将 SQL 导入同一数据库或新的空数据库：

```sh
set -a; . ./.env; set +a
docker compose stop api
mysql -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" -p "$MYSQL_DATABASE" < backups/mes.sql
docker compose start api
```

历史数据迁移需要先映射字段，并在停机窗口内执行一次性导入脚本；附件必须重新校验 SHA-256。
