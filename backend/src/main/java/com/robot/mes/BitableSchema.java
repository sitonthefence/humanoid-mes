package com.robot.mes;

import java.util.*;

/** Field definitions shared by provisioning and record conversion. */
final class BitableSchema {
    enum Kind {
        TEXT(1), INTEGER(2), DECIMAL(1), BOOLEAN(7), FILE(17);
        final int type;
        Kind(int type) { this.type=type; }
    }
    record Table(String name, Map<String,Kind> fields, Map<String,Object> defaults, List<List<String>> unique) {}
    static final Map<String,Table> TABLES=new LinkedHashMap<>();
    static {
        table("app_user", "username password_hash display_name role enabled:b auth_version:i created_at", Map.of("enabled",true,"auth_version",0L), "username");
        table("bom_version", "code product_model revision status created_at", Map.of("status","DRAFT"), "code,revision");
        table("bom_slot", "bom_id:i position material_name material_code required:b active:b", Map.of("active",true), "bom_id,position");
        table("test_spec", "bom_id:i code name unit lower_limit:d upper_limit:d required:b active:b", Map.of("active",true), "bom_id,code");
        table("software_spec", "bom_id:i position name active:b", Map.of("active",true), "bom_id,position");
        table("inspection_spec", "bom_id:i code name standard active:b", Map.of("active",true), "bom_id,code");
        table("work_order", "order_no bom_id:i quantity:i sn_mode sn_start sn_end status created_at", Map.of("status","OPEN"), "order_no");
        table("work_order_sn", "work_order_id:i ordinal:i sn robot_id:i created_at", Map.of());
        table("repair_order", "order_no robot_id:i defect_id:i description status resolution created_by closed_by closed_at created_at", Map.of("status","OPEN"), "order_no");
        table("robot", "sn order_id:i configuration_version:i status force_released:b created_at", Map.of("configuration_version",0L,"status","BUILDING","force_released",false), "sn");
        table("component_material", "material_code requires_serial:b created_at", Map.of(), "material_code");
        table("component", "sn batch_no material_code hardware_revision state created_at", Map.of("state","AVAILABLE"));
        table("assembly", "robot_id:i component_id:i repair_order_id:i position installed_by installed_at removed_at remove_reason", Map.of());
        table("repair_part", "repair_order_id:i robot_id:i position component_id:i replaced_component_id:i created_at", Map.of(), "repair_order_id,component_id");
        table("config_record", "robot_id:i kind name config_value software_spec_id:i requires_recalibration:b configuration_version:i actor created_at", Map.of("requires_recalibration",false));
        table("test_run", "event_id robot_id:i spec_id:i configuration_version:i measured_value:d passed:b actor created_at", Map.of(), "event_id");
        table("inspection_run", "robot_id:i spec_id:i configuration_version:i passed:b note actor created_at", Map.of());
        table("defect", "robot_id:i description status resolution opened_by closed_by created_at closed_at", Map.of("status","OPEN"));
        table("release_record", "robot_id:i configuration_version:i approved_by forced:b note created_at", Map.of("forced",false));
        table("attachment", "robot_id:i filename content_type byte_size:i sha256 file_token file:f uploaded_by created_at", Map.of());
        table("audit_log", "actor action entity details created_at", Map.of());
        table("erp_outbox", "event_id event_type payload state external_document_no created_at acknowledged_at", Map.of("state","PENDING"), "event_id");
    }
    private static void table(String name,String columns,Map<String,Object> defaults,String... unique) {
        Map<String,Kind> fields=new LinkedHashMap<>();
        fields.put("_mes_key",Kind.TEXT);
        fields.put("_mes_tx",Kind.TEXT);
        fields.put("id",Kind.INTEGER);
        for(String column:columns.split(" ")) {
            String[] parts=column.split(":");
            fields.put(parts[0],parts.length==1?Kind.TEXT:switch(parts[1]) {
                case "i" -> Kind.INTEGER; case "d" -> Kind.DECIMAL; case "b" -> Kind.BOOLEAN; case "f" -> Kind.FILE;
                default -> throw new IllegalArgumentException(column);
            });
        }
        TABLES.put(name,new Table(name,fields,defaults,Arrays.stream(unique).map(s->List.of(s.split(","))).toList()));
    }
    static Map<String,Kind> commitFields() {
        Map<String,Kind> fields=new LinkedHashMap<>();
        fields.put("_mes_key",Kind.TEXT); fields.put("sequence",Kind.INTEGER); fields.put("created_at",Kind.TEXT);
        return fields;
    }
    private BitableSchema() {}
}
