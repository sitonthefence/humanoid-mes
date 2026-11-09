# 人形机器人试制 MES

Vue 3 + TypeScript 前端，Java 25 / Spring Boot 后端，**使用飞书多维表格持久化全部业务数据**。无需安装 MySQL、Redis 或对象存储。前端访问本项目 `/api`，飞书应用凭据只保存在后端。

覆盖：产品与 BOM、工单、整机与组件建档、装配追溯、软件与标定、数值测试、缺陷返修、质量放行、附件、账号权限、审计及 ERP 事件人工回执。ERP 回执只保存单据号，不执行 ERP 过账；系统不执行刷机、标定算法或测试台驱动。

## 快速启动

环境：Docker Engine/Desktop（含 Compose v2）、Node.js 22.12+ 或 24。首次构建需要访问 Docker Hub、Maven Central、npm；后端运行需要访问飞书开放平台。

1. 创建飞书企业自建应用，开通多维表格及素材上传/下载权限并发布应用。
2. 新建一份空的飞书多维表格，在表格中将该应用添加为可编辑的文档应用。
3. 在项目根目录执行 `node scripts/init-env.mjs`，编辑 `.env` 中的三项凭据：

```dotenv
FEISHU_APP_ID=cli_你的应用ID
FEISHU_APP_SECRET=你的应用Secret
FEISHU_BITABLE_APP_TOKEN=多维表格URL中base后面的token
```

4. 启动：

```sh
docker compose up -d --build
docker compose logs --tail=100 api
```

访问 **http://localhost:8088**。管理员账号 `admin`，初始密码保存在 `.env` 的 `ADMIN_INITIAL_PASSWORD`。首次启动自动创建 `mes_` 前缀的 15 张业务数据表和 1 张提交表。初始化脚本会保留现有密码，只补充缺少的飞书配置项。首次建表及每次操作的耗时取决于飞书网络和配额。

详细权限、app_token 获取方式、字段与故障处理见 [飞书接入配置](docs/FEISHU.md)。需要演示数据时，在首次启动前设置 `DEMO_DATA=true`；默认不生成演示数据。管理员密码仅在账号表为空时初始化，更改 `.env` 不会重置已存在的密码。

## 本地开发

环境：Java 25、Maven 3.9+、Node.js 22.12+ 或 24。

先完成上述 `.env` 配置，后端会从项目根目录或当前目录自动加载 `.env`，系统环境变量优先：

```sh
cd backend
mvn spring-boot:run
```

另开终端：

```sh
cd frontend
npm ci
npm run dev
```

访问 Vite 输出的地址，通常为 **http://localhost:5173**。Vite 将 `/api` 代理到 `127.0.0.1:8080`。飞书 Secret 和访问令牌不应放入 `VITE_*`、前端源码或浏览器存储。

## 验证与构建

```sh
cd backend
mvn test
mvn package
```

集成测试启动本地飞书 HTTP 模拟服务，验证真实请求格式、分页、业务流程、权限、附件、提交失败与备份恢复；无需飞书凭据，也不会访问真实表格。

```sh
cd frontend
npm ci
npm run build
```

部署后，可运行 `node scripts/smoke.mjs` 对真实服务执行完整流程。它会创建 `SMOKE-*` 业务数据并上传附件。默认使用 `.env` 中的初始管理员密码；已改密时使用 `MES_ADMIN_PASSWORD`。`MES_BASE_URL`、`MES_USERNAME` 可覆盖服务地址和账号。

## 数据一致性与适用范围

此版本适合单工厂、小规模试制，**同一多维表格与表名前缀只能运行一个 API 实例**。后端串行校验工单容量、SN 唯一、装配占用、测试 eventId、角色和放行条件。飞书没有本项目所需的跨表数据库事务，因此修改采用追加版本，全部业务、审计及 ERP 事件写入后，再写入 `mes_commit` 提交标记。MES 只读取已提交的最新版本；失败的未提交记录不会参与业务判断。提交成功但响应丢失时，先刷新页面确认结果再重试。

飞书原始表中会保留同一业务 ID 的历史版本；只在 MES 中执行业务修改，勿直接修改/删除技术字段、版本行或提交表。列表和统计由后端分页读取飞书记录后计算，历史行会占用飞书记录配额，不适合高频产线数据采集或大规模并发。扩容前需要设计版本归档及索引。详见 [数据模型](docs/DATA-MODEL.md)。

## 业务规则

- 工单使用已发布的 BOM，整机建档不得超过计划数量。
- 组件同时只能安装到一个整机的一个位置，物料编码须匹配 BOM；拆下后进入待检，由质量人员检验放行。
- 装配、拆卸、软件/标定记录、返修关闭会递增配置版本；旧测试保留，但不参与当前版本放行。
- 放行要求：必装件齐全、有软件记录、当前配置已标定、无未结缺陷、当前版本全部必测项的最新结果通过。
- 已放行整机登记缺陷后撤销当前放行并重新打开工单，返修后须重新标定、复测；历史放行保留。
- 测试 `eventId` 相同且内容相同返回原记录，内容不同返回 409。SN、物料、安装位置按大小写敏感匹配。
- 附件通过后端上传到飞书素材，关联到附件表。单文件最大 10MB，下载需登录并校验 SHA-256。
- 时间以 UTC ISO 8601 文本保存；测试上下限和测量值以十进制文本存储，后端用 BigDecimal 比较，避免飞书数字字段精度损失。

## 权限

| 角色 | 权限 |
|---|---|
| ADMIN | 全部业务、账号创建、质量放行 |
| ENGINEER | 产品工艺、工单、整机组件、装配、软件/标定、测试、缺陷处理、ERP 事件及审计 |
| OPERATOR | 整机组件建档、装配拆卸、测试、附件、缺陷登记 |
| QUALITY | 测试、附件、缺陷处理、待检组件检验、整机放行、审计 |
| VIEWER | 工作台、BOM、工单、整机组件及附件只读 |

所有角色可修改本人密码。JWT 有效期 8 小时，密码修改后旧令牌失效。飞书表格同时包含密码哈希、生产数据及审计记录，应限制该表格的共享范围。应用仍使用 MES 账号登录，未改为飞书单点登录。

## 备份恢复

备份前停止 API 写入。备份脚本直接读取飞书，导出所有版本、提交标记、账号哈希及附件内容，保存为 `backups/mes-*.json`：

```sh
docker compose stop api
node scripts/backup.mjs
docker compose start api
```

恢复前停止 API，将 `.env` 指向**新空多维表格**或未使用的 `FEISHU_TABLE_PREFIX`，再执行：

```sh
node scripts/restore.mjs backups/你的备份.json --confirm
docker compose up -d --force-recreate api
```

恢复会重新上传附件并替换文件 token，最后导入提交标记；已有目标 MES 表时会拒绝恢复。恢复失败应换用新的空表或前缀重试。备份包含敏感生产数据和账号哈希，请保存到独立受限介质。旧 MySQL SQL 备份不适用于此脚本；旧表结构仅保留于 `docs/legacy/V1__schema.sql`，历史 MySQL 数据不会自动迁入新表。

## 文件说明

- `frontend/src/api.ts`：前端统一访问 MES API；`App.vue`：业务页面。
- `backend/src/main/java/com/robot/mes/FeishuClient.java`：飞书鉴权、建表、分页及素材 API。
- `BitableSchema.java`：字段定义；`BitableStore.java`、`BitableTransactionManager.java`：版本与提交控制。
- `MesService.java`：业务规则；`AuthController.java`、`SecurityConfig.java`：账号和权限。
- `compose.yaml`：API 与前端部署；`scripts/`：配置、验收、备份恢复。
- [API](docs/API.md)、[验证说明](docs/VERIFICATION.md)。
