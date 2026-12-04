# 数据模型

所有持久化数据保存在 MySQL 8。可执行的字段白名单在 `backend/src/main/java/com/robot/mes/DatabaseSchema.java`，初始化 DDL 在 `backend/src/main/resources/schema.sql`。

业务表使用自增 `BIGINT id`。BOM、工单、整机、组件、装配、测试、检验、返修、放行、审计和 ERP outbox 通过数值 ID 关联。唯一性由 MySQL 唯一索引和 `MySqlStore` 的业务校验共同保证，查询只允许使用白名单表名和字段名。

时间以 UTC ISO-8601 文本保存，接口返回格式稳定；测量值和上下限使用 MySQL `DECIMAL(30,12)` 并在 Java 中以 `BigDecimal` 比较。状态、角色和业务流程的合法值由 `MesService` 校验。

每个 `@Transactional` 业务操作使用同一个 MySQL 事务。校验失败或任何写入失败都会回滚整次操作，业务记录、审计记录和 ERP outbox 保持一致。

附件表保存文件名、类型、大小、SHA-256、上传人和 `LONGBLOB` 内容。详情接口只返回元数据；下载需要登录，并在响应前重新校验字节数和 SHA-256。单文件最大 10 MB。

列表和统计由 MySQL 查询结果在服务层组装，审计接口按 50 条分页。历史数据和附件容量由数据库磁盘空间决定，生产环境需要配置备份、归档和监控策略。
