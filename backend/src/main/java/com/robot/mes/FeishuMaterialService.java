package com.robot.mes;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class FeishuMaterialService {
    private static final Logger log = LoggerFactory.getLogger(FeishuMaterialService.class);
    private static final String MATERIAL_CODE = "物料编码";
    private static final String MATERIAL_NAME = "物料名称";
    private static final String SPECIFICATION = "规格型号";
    private final RestClient feishu;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final String appId;
    private final String appSecret;
    private final String bitableAppToken;
    private final String wikiNodeToken;
    private final String tableId;
    private final String viewId;

    public FeishuMaterialService(
        RestClient.Builder builder,
        JdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        @Value("${feishu.base-url}") String baseUrl,
        @Value("${feishu.app-id:}") String appId,
        @Value("${feishu.app-secret:}") String appSecret,
        @Value("${feishu.bitable-app-token:}") String bitableAppToken,
        @Value("${feishu.wiki-node-token:}") String wikiNodeToken,
        @Value("${feishu.table-id:}") String tableId,
        @Value("${feishu.view-id:}") String viewId
    ) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(5));
        requestFactory.setReadTimeout(Duration.ofSeconds(20));
        this.feishu = builder.baseUrl(baseUrl).requestFactory(requestFactory).build();
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.appId = appId;
        this.appSecret = appSecret;
        this.bitableAppToken = bitableAppToken;
        this.wikiNodeToken = wikiNodeToken;
        this.tableId = tableId;
        this.viewId = viewId;
    }

    public Material lookup(String materialCode) {
        String code = materialCode == null ? "" : materialCode.trim();
        if (code.isEmpty()) throw ApiError.bad("请输入物料编码");
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(
                "SELECT material_code, material_name, specification FROM material_master WHERE material_code=? AND active=TRUE",
                code);
        } catch (DataAccessException e) {
            throw new IllegalStateException("读取物料主数据失败", e);
        }
        if (rows.isEmpty()) {
            Long activeCount = jdbc.queryForObject("SELECT COUNT(*) FROM material_master WHERE active=TRUE", Long.class);
            if (activeCount == null || activeCount == 0)
                throw new ApiError(HttpStatus.SERVICE_UNAVAILABLE, "物料主数据尚未同步，请先配置飞书同步");
            throw new ApiError(HttpStatus.NOT_FOUND, "有效物料中未找到编码：" + code);
        }
        Map<String, Object> row = rows.getFirst();
        return new Material((String) row.get("material_code"), (String) row.get("material_name"),
            (String) row.get("specification"));
    }

    public List<Material> suggestions(String query) {
        String keyword = query == null ? "" : query.trim();
        if (keyword.length() > 80) throw ApiError.bad("物料搜索内容不能超过80个字符");

        List<Map<String, Object>> rows;
        try {
            if (keyword.isEmpty()) {
                rows = jdbc.queryForList("""
                    SELECT material_code, material_name, specification
                    FROM material_master
                    WHERE active=TRUE
                    ORDER BY material_code
                    LIMIT 20
                    """);
            } else {
                String term = keyword.toLowerCase(Locale.ROOT);
                rows = jdbc.queryForList("""
                    SELECT material_code, material_name, specification
                    FROM material_master
                    WHERE active=TRUE
                      AND (
                        LOCATE(?, LOWER(material_code)) > 0
                        OR LOCATE(?, LOWER(material_name)) > 0
                        OR LOCATE(?, LOWER(specification)) > 0
                      )
                    ORDER BY material_code
                    LIMIT 20
                    """, term, term, term);
            }
        } catch (DataAccessException e) {
            throw new IllegalStateException("读取物料主数据失败", e);
        }
        return rows.stream().map(row -> new Material((String) row.get("material_code"),
            (String) row.get("material_name"), (String) row.get("specification"))).toList();
    }

    public int sync() {
        validateConfiguration();
        String accessToken = tenantAccessToken();
        String appToken = resolveAppToken(accessToken);
        List<Material> materials = fetchMaterials(accessToken, appToken);
        if (materials.isEmpty()) throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY,
            "飞书有效物料视图返回 0 条记录，已保留 MySQL 中现有物料数据");

        Set<String> codes = new HashSet<>();
        for (Material material : materials) {
            if (!codes.add(material.materialCode()))
                throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY,
                    "飞书有效物料视图中存在重复物料编码：" + material.materialCode());
        }

        String syncedAt = Instant.now().toString();
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE material_master SET active=FALSE");
            for (Material material : materials) {
                jdbc.update("""
                    INSERT INTO material_master (material_code, material_name, specification, active, synced_at)
                    VALUES (?, ?, ?, TRUE, ?)
                    ON DUPLICATE KEY UPDATE
                      material_name=VALUES(material_name),
                      specification=VALUES(specification),
                      active=TRUE,
                      synced_at=VALUES(synced_at)
                    """, material.materialCode(), material.materialName(), material.specification(), syncedAt);
            }
        });
        log.info("Synchronized {} active materials from Feishu", materials.size());
        return materials.size();
    }

    private void validateConfiguration() {
        if (appId.isBlank() || appSecret.isBlank())
            throw new FeishuIntegrationException(HttpStatus.SERVICE_UNAVAILABLE,
                "飞书同步未配置：请设置 FEISHU_APP_ID 和 FEISHU_APP_SECRET");
        if (bitableAppToken.isBlank() && wikiNodeToken.isBlank())
            throw new FeishuIntegrationException(HttpStatus.SERVICE_UNAVAILABLE,
                "飞书同步未配置：请设置 FEISHU_BITABLE_APP_TOKEN 或 FEISHU_WIKI_NODE_TOKEN");
        if (tableId.isBlank() || viewId.isBlank())
            throw new FeishuIntegrationException(HttpStatus.SERVICE_UNAVAILABLE,
                "飞书同步未配置：请设置 FEISHU_TABLE_ID 和 FEISHU_VIEW_ID");
    }

    private String tenantAccessToken() {
        JsonNode response = execute(feishu.post()
            .uri("/open-apis/auth/v3/tenant_access_token/internal")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("app_id", appId, "app_secret", appSecret)));
        String token = response.path("tenant_access_token").asText();
        if (token.isBlank()) throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书未返回 tenant_access_token");
        return token;
    }

    private String resolveAppToken(String accessToken) {
        if (!bitableAppToken.isBlank()) return bitableAppToken;
        JsonNode response = execute(feishu.get()
            .uri(uri -> uri.path("/open-apis/wiki/v2/spaces/get_node")
                .queryParam("token", wikiNodeToken).build())
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
        JsonNode node = response.path("data").path("node");
        if (!"bitable".equals(node.path("obj_type").asText()))
            throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书知识库节点不是多维表格（obj_type 必须为 bitable）");
        String appToken = node.path("obj_token").asText();
        if (appToken.isBlank()) throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书未返回多维表格 app_token");
        return appToken;
    }

    private List<Material> fetchMaterials(String accessToken, String appToken) {
        List<Material> result = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        String pageToken = null;
        boolean hasMore;
        do {
            String currentPageToken = pageToken;
            JsonNode response = execute(feishu.post()
                .uri(uri -> {
                    var builder = uri.path("/open-apis/bitable/v1/apps/{appToken}/tables/{tableId}/records/search")
                        .queryParam("page_size", 500);
                    if (currentPageToken != null) builder.queryParam("page_token", currentPageToken);
                    return builder.build(appToken, tableId);
                })
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("view_id", viewId, "field_names", List.of(MATERIAL_CODE, MATERIAL_NAME, SPECIFICATION))));
            JsonNode data = response.path("data");
            JsonNode items = data.path("items");
            if (!items.isArray()) throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书物料接口返回格式无效：data.items 缺失");
            for (JsonNode item : items) {
                Material material = parseMaterialRecord(item);
                if (!codes.add(material.materialCode()))
                    throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY,
                        "飞书有效物料视图中存在重复物料编码：" + material.materialCode());
                result.add(material);
            }
            hasMore = data.path("has_more").asBoolean(false);
            pageToken = data.path("page_token").asText(null);
            if (hasMore && (pageToken == null || pageToken.isBlank()))
                throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书物料接口分页缺少 page_token");
        } while (hasMore);
        return result;
    }

    private JsonNode execute(RestClient.RequestHeadersSpec<?> request) {
        try {
            JsonNode response = request.retrieve().body(JsonNode.class);
            if (response == null) throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书接口返回空响应");
            int code = response.path("code").asInt(-1);
            if (code != 0)
                throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY,
                    "飞书接口错误 " + code + "：" + response.path("msg").asText("未知错误"));
            return response;
        } catch (RestClientResponseException e) {
            throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书接口 HTTP 错误：" + e.getStatusCode().value(), e);
        }
    }

    static Material parseMaterialRecord(JsonNode item) {
        try {
            return parseMaterial(item.path("fields"));
        } catch (FeishuIntegrationException e) {
            String recordId = item.path("record_id").asText();
            String record = recordId.isBlank() ? "" : "（record_id=" + recordId + "）";
            throw new FeishuIntegrationException(e.status, "飞书有效物料记录" + record + "无效：" + e.getMessage(), e);
        }
    }

    static Material parseMaterial(JsonNode fields) {
        if (fields == null || !fields.isObject())
            throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书物料记录缺少 fields");
        String code = text(fields.get(MATERIAL_CODE));
        String name = text(fields.get(MATERIAL_NAME));
        String specification = text(fields.get(SPECIFICATION));
        if (code.isBlank() || name.isBlank())
            throw new FeishuIntegrationException(HttpStatus.BAD_GATEWAY, "飞书有效物料记录必须包含物料编码和物料名称");
        return new Material(code, name, specification);
    }

    private static String text(JsonNode value) {
        if (value == null || value.isNull()) return "";
        if (value.isTextual() || value.isNumber() || value.isBoolean()) return value.asText().trim();
        if (value.isArray()) {
            StringBuilder result = new StringBuilder();
            value.forEach(item -> result.append(text(item)));
            return result.toString().trim();
        }
        if (value.isObject()) {
            for (String key : List.of("text", "name", "value"))
                if (value.has(key)) return text(value.get(key));
        }
        return "";
    }

    record Material(String materialCode, String materialName, String specification) {}
}
