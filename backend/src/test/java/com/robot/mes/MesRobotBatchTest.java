package com.robot.mes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class MesRobotBatchTest {
    @Test
    void assignsNextReservedSerialsInOrderForRequestedQuantity() {
        MySqlStore db = mock(MySqlStore.class);
        var order = Map.<String, Object>of("id", 7L, "order_no", "WO-00007", "quantity", 3, "status", "OPEN");
        var serials = new ArrayList<>(List.of(serial(1, "S001"), serial(2, "S002"), serial(3, "S003")));
        when(db.one("work_order", 7L)).thenReturn(order);
        when(db.count(eq("robot"), any(Object[].class))).thenReturn(0L);
        when(db.rows(eq("work_order_sn"), any(Object[].class))).thenReturn(serials);
        AtomicLong ids = new AtomicLong(100);
        when(db.insert(anyString(), any(Object[].class))).thenAnswer(invocation -> ids.getAndIncrement());
        doAnswer(invocation -> {
            long id = invocation.getArgument(1);
            String field = invocation.getArgument(2);
            Object value = invocation.getArgument(3);
            if ("robot_id".equals(field)) {
                serials.stream().filter(row -> ((Number) row.get("id")).longValue() == id)
                    .findFirst().orElseThrow().put("robot_id", value);
            }
            return null;
        }).when(db).update(eq("work_order_sn"), anyLong(), any(), any());

        var service = new MesService(db, new ObjectMapper(), mock(FeishuMaterialService.class));
        var result = service.createRobotBatch(new MesService.RobotBatch(7L, 2, List.of()), "operator");

        assertEquals("WO-00007", result.get("orderNo"));
        assertEquals(2, result.get("created"));
        var created = (List<?>) result.get("robots");
        assertEquals("S001", ((Map<?, ?>) created.get(0)).get("sn"));
        assertEquals("S002", ((Map<?, ?>) created.get(1)).get("sn"));
    }

    private static Map<String, Object> serial(long id, String sn) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", id);
        row.put("sn", sn);
        row.put("robot_id", null);
        return row;
    }
}
