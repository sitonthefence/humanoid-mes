# 验证说明

本次存储层迁移已完成以下静态检查：

- Maven 依赖包含 `spring-boot-starter-jdbc` 和 MySQL Connector/J。
- `application.yml` 配置 MySQL DataSource、连接池和 SQL 初始化。
- `schema.sql` 覆盖 `DatabaseSchema` 中的全部业务表和附件 BLOB 字段。
- `MySqlStore` 使用参数化 SQL，表名和字段名经过白名单校验。
- `@Transactional` 使用 `DataSourceTransactionManager`，附件上传和下载均直接使用 MySQL。
- Compose 包含带健康检查的 MySQL 8.4 服务，并在 API 启动前等待数据库就绪。

当前执行环境无法从 Maven Central 下载缺失的 Spring Boot parent，因此 `mvn package` 尚未完成；在可访问 Maven Central 的环境中应执行：

```sh
cd backend
mvn test
mvn package
```

随后执行 `docker compose up -d --build`，使用 `scripts/smoke.mjs` 验证登录、BOM、工单、整机、装配、测试、放行、返修和附件全流程。
