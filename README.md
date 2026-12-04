# 人形机器人 MES

Vue 3 + TypeScript 前端，Java 25 / Spring Boot 后端，使用 MySQL 8 持久化业务数据和附件。前端只访问后端 `/api`，数据库账号和 JWT 密钥只配置在后端环境中。

## 快速启动

需要 Docker Engine/Desktop（Compose v2）、Node.js 22.12+（仅本地开发需要）和 Maven 3.9+（仅本地开发需要）。

首次启动前生成本地配置：

```sh
node scripts/init-env.mjs
```

脚本会生成 MySQL 用户密码、管理员初始密码和 JWT 密钥，全部保存在项目根目录 `.env`。请将该 MySQL 用户和密码配置到已有数据库中，或将 `.env` 中的 `MYSQL_USER`、`MYSQL_PASSWORD` 改为已有账号。也可以复制 `.env.example` 手工填写。

确认 `.env` 中 `MYSQL_HOST` 指向已有的 MySQL 服务器（本机示例为 `10.128.0.238`），并确保数据库和用户已创建，然后启动 API 和前端：

```sh
docker compose up -d --build
docker compose logs --tail=100 api
```

访问 **http://localhost:8088**，管理员账号为 `admin`，初始密码在 `.env` 的 `ADMIN_INITIAL_PASSWORD` 中。Compose 不会启动或管理 MySQL；API 首次启动会在指定数据库中自动执行 `backend/src/main/resources/schema.sql`。

### 飞书物料主数据

在根目录 `.env` 配置飞书应用的 `FEISHU_APP_ID`、`FEISHU_APP_SECRET`，并填写 `FEISHU_TABLE_ID`、`FEISHU_VIEW_ID`。截图中的链接是 `/wiki/<节点token>?table=<表ID>&view=<视图ID>` 格式时，将节点 token 填入 `FEISHU_WIKI_NODE_TOKEN`；应用会自动解析多维表格 app token。应用需要读取该知识库节点和多维表格的权限，并已被添加到相应资源。不要把应用 Secret 提交到代码仓库或发在聊天中。

设置 `FEISHU_SYNC_ENABLED=true` 后，后端启动时会同步“有效物料”视图，并按 `FEISHU_SYNC_INTERVAL_MS`（默认 15 分钟）刷新 MySQL 缓存。BOM 装配位置输入物料编码后会自动填充物料名称和规格型号；无匹配编码不能保存。

启用演示数据：

```dotenv
DEMO_DATA=true
```

然后重启 API。初始化是幂等的，不会覆盖已有密码或业务数据。

## 本地开发

先启动一个 MySQL 8 实例，并在 `.env` 设置 `MYSQL_URL`、`MYSQL_USER` 和 `MYSQL_PASSWORD`，再运行：

```sh
cd backend
mvn spring-boot:run

cd frontend
npm ci
npm run dev
```

Vite 默认在 `http://localhost:5173`，并将 `/api` 代理到 `http://127.0.0.1:8080`。

## 数据和备份

所有业务表、审计记录、ERP outbox 和附件都在 MySQL 中。附件以 `LONGBLOB` 保存，并在下载时重新计算 SHA-256。生产环境请定期使用 `mysqldump` 备份，并在恢复前停止 API：

```sh
set -a; . ./.env; set +a
mysqldump -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" -p --single-transaction "$MYSQL_DATABASE" > backups/mes.sql
mysql -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" -p "$MYSQL_DATABASE" < backups/mes.sql
```

详见 [MySQL 接入说明](docs/MYSQL.md)、[API](docs/API.md) 和 [数据模型](docs/DATA-MODEL.md)。

## 主要代码

- `backend/src/main/java/com/robot/mes/MySqlStore.java`：参数化 JDBC 数据访问和唯一性校验。
- `backend/src/main/java/com/robot/mes/DatabaseTransactionManager.java`：MySQL 事务管理器。
- `backend/src/main/java/com/robot/mes/MesService.java`：MES 业务规则。
- `backend/src/main/resources/schema.sql`：MySQL 8 初始化结构。
- `compose.yaml`：API 和前端容器编排；MySQL 由外部服务器提供。
