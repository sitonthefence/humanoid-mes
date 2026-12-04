package com.robot.mes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;

class FeishuMaterialServiceTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void parsesMaterialFieldsIncludingFeishuRichTextValues() throws Exception {
        var fields = json.readTree("""
            {
              "物料编码": "WIH-000005",
              "物料名称": "连接器",
              "规格型号": [{"text": "双头刺破端子 400mm"}]
            }
            """);

        assertEquals(new FeishuMaterialService.Material("WIH-000005", "连接器", "双头刺破端子 400mm"),
            FeishuMaterialService.parseMaterial(fields));
    }

    @Test
    void rejectsRecordsWithoutRequiredMaterialCode() throws Exception {
        var fields = json.readTree("""
            {
              "物料名称": "连接器",
              "规格型号": "400mm"
            }
            """);

        assertThrows(IllegalStateException.class, () -> FeishuMaterialService.parseMaterial(fields));
    }

    @Test
    void includesRecordIdWhenRequiredFieldsAreMissing() throws Exception {
        var item = json.readTree("""
            {
              "record_id": "rec123",
              "fields": {"物料名称": "连接器"}
            }
            """);

        var error = assertThrows(FeishuIntegrationException.class,
            () -> FeishuMaterialService.parseMaterialRecord(item));

        assertTrue(error.getMessage().contains("rec123"));
        assertTrue(error.getMessage().contains("物料编码和物料名称"));
    }

    @Test
    void suggestionsSearchMaterialCodeNameAndSpecification() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of(
            "material_code", "M-001",
            "material_name", "关节电机",
            "specification", "额定扭矩 40Nm"
        )));
        var service = new FeishuMaterialService(RestClient.builder(), jdbc,
            mock(PlatformTransactionManager.class), "http://localhost", "", "", "", "", "", "");

        var suggestions = service.suggestions("40Nm");

        assertEquals(new FeishuMaterialService.Material("M-001", "关节电机", "额定扭矩 40Nm"),
            suggestions.getFirst());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> parameters = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(sql.capture(), parameters.capture());
        assertTrue(sql.getValue().contains("LOWER(material_code)"));
        assertTrue(sql.getValue().contains("LOWER(material_name)"));
        assertTrue(sql.getValue().contains("LOWER(specification)"));
        assertEquals(List.of("40nm", "40nm", "40nm"), List.of(parameters.getValue()));
    }
}
