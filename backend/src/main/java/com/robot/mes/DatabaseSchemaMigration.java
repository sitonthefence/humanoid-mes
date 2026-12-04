package com.robot.mes;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DatabaseSchemaMigration implements ApplicationRunner {
    private final JdbcTemplate jdbc;

    public DatabaseSchemaMigration(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        Integer calibrationColumns = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='bom_version' AND column_name='calibration_required'
            """, Integer.class);
        if (calibrationColumns == null) throw new IllegalStateException("无法检查 bom_version.calibration_required 数据库迁移状态");
        if (calibrationColumns == 0)
            jdbc.execute("ALTER TABLE bom_version ADD COLUMN calibration_required BOOLEAN NOT NULL DEFAULT FALSE AFTER revision");

        Integer columns = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='bom_slot' AND column_name='material_spec'
            """, Integer.class);
        if (columns == null) throw new IllegalStateException("无法检查 bom_slot.material_spec 数据库迁移状态");
        if (columns == 0) jdbc.execute("ALTER TABLE bom_slot ADD COLUMN material_spec VARCHAR(1000) NULL AFTER material_name");
    }
}
