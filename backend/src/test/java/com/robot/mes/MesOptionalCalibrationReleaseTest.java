package com.robot.mes;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MesOptionalCalibrationReleaseTest {
    @Test
    void doesNotBlockReleaseWhenNoCalibrationWasRecorded() {
        MySqlStore db = mock(MySqlStore.class);
        when(db.one("work_order", 7L)).thenReturn(Map.of("bom_id", 9L));
        when(db.one("bom_version", 9L)).thenReturn(Map.of("calibration_required", false));
        when(db.rows(anyString(), any(Object[].class))).thenAnswer(invocation -> new ArrayList<Map<String, Object>>());
        when(db.count(anyString(), any(Object[].class))).thenReturn(0L);

        var service = new MesService(db, new ObjectMapper(), mock(FeishuMaterialService.class));
        var robot = Map.<String, Object>of("id", 1L, "order_id", 7L, "configuration_version", 0L);

        assertTrue(service.blockers(robot).isEmpty());
    }

    @Test
    void blocksReleaseWhenBomRequiresCalibrationAndNoneWasRecorded() {
        MySqlStore db = mock(MySqlStore.class);
        when(db.one("work_order", 7L)).thenReturn(Map.of("bom_id", 9L));
        when(db.one("bom_version", 9L)).thenReturn(Map.of("calibration_required", true));
        when(db.rows(anyString(), any(Object[].class))).thenAnswer(invocation -> new ArrayList<Map<String, Object>>());
        when(db.count(anyString(), any(Object[].class))).thenReturn(0L);

        var service = new MesService(db, new ObjectMapper(), mock(FeishuMaterialService.class));
        var robot = Map.<String, Object>of("id", 1L, "order_id", 7L, "configuration_version", 0L);

        assertTrue(service.blockers(robot).contains("尚未记录标定"));
    }

    @Test
    void requiresSoftwareVersionWhenBomDefinesSoftwareRequirements() {
        MySqlStore db = mock(MySqlStore.class);
        when(db.one("work_order", 7L)).thenReturn(Map.of("bom_id", 9L));
        when(db.rows(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            if ("software_spec".equals(invocation.getArgument(0))) {
                return new ArrayList<>(java.util.List.of(
                    Map.<String, Object>of("id", 10L, "position", "主控制器", "name", "运动控制软件")));
            }
            return new ArrayList<Map<String, Object>>();
        });
        when(db.count(anyString(), any(Object[].class))).thenReturn(0L);

        var service = new MesService(db, new ObjectMapper(), mock(FeishuMaterialService.class));
        var robot = Map.<String, Object>of("id", 1L, "order_id", 7L, "configuration_version", 0L);

        assertTrue(service.blockers(robot).contains("尚未记录软件版本：主控制器 / 运动控制软件"));
    }
}
