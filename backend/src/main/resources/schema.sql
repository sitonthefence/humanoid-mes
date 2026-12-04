-- MES schema for MySQL 8.0+.  The application uses UTC ISO-8601 text for
-- timestamps so API responses keep the same representation in every timezone.
CREATE TABLE IF NOT EXISTS app_user (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(60) NOT NULL UNIQUE,
  password_hash VARCHAR(100) NOT NULL,
  display_name VARCHAR(80) NOT NULL,
  role VARCHAR(20) NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  auth_version BIGINT NOT NULL DEFAULT 0,
  created_at VARCHAR(40) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS bom_version (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(60) NOT NULL,
  product_model VARCHAR(80) NOT NULL,
  revision VARCHAR(40) NOT NULL,
  calibration_required BOOLEAN NOT NULL DEFAULT FALSE,
  status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
  created_at VARCHAR(40) NOT NULL,
  UNIQUE KEY uq_bom_code_revision (code, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS bom_slot (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  bom_id BIGINT NOT NULL,
  position VARCHAR(80) NOT NULL,
  material_name VARCHAR(120),
  material_spec VARCHAR(1000),
  material_code VARCHAR(80) NOT NULL,
  required BOOLEAN NOT NULL DEFAULT TRUE,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_bom_slot (bom_id, position),
  KEY idx_bom_slot_bom (bom_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS material_master (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  material_code VARCHAR(80) NOT NULL COLLATE utf8mb4_0900_as_cs,
  material_name VARCHAR(120) NOT NULL,
  specification VARCHAR(1000) NOT NULL DEFAULT '',
  active BOOLEAN NOT NULL DEFAULT TRUE,
  synced_at VARCHAR(40) NOT NULL,
  UNIQUE KEY uq_material_master_code (material_code),
  KEY idx_material_master_active (active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS test_spec (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  bom_id BIGINT NOT NULL,
  code VARCHAR(60) NOT NULL,
  name VARCHAR(100) NOT NULL,
  unit VARCHAR(30) NOT NULL,
  lower_limit DECIMAL(30,12) NOT NULL,
  upper_limit DECIMAL(30,12) NOT NULL,
  required BOOLEAN NOT NULL DEFAULT TRUE,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_test_spec (bom_id, code),
  KEY idx_test_spec_bom (bom_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS software_spec (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  bom_id BIGINT NOT NULL,
  position VARCHAR(80) NOT NULL,
  name VARCHAR(100) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_software_spec (bom_id, position)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS inspection_spec (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  bom_id BIGINT NOT NULL,
  code VARCHAR(60) NOT NULL,
  name VARCHAR(100) NOT NULL,
  standard VARCHAR(1000) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  UNIQUE KEY uq_inspection_spec (bom_id, code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS work_order (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  order_no VARCHAR(60) NOT NULL UNIQUE,
  bom_id BIGINT NOT NULL,
  quantity INT NOT NULL,
  sn_mode VARCHAR(20),
  sn_start VARCHAR(80),
  sn_end VARCHAR(80),
  status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  created_at VARCHAR(40) NOT NULL,
  KEY idx_work_order_bom (bom_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS work_order_sn (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_order_id BIGINT NOT NULL,
  ordinal BIGINT NOT NULL,
  sn VARCHAR(80) NOT NULL,
  robot_id BIGINT,
  created_at VARCHAR(40) NOT NULL,
  UNIQUE KEY uq_work_order_sn (work_order_id, ordinal),
  UNIQUE KEY uq_planned_sn (sn),
  KEY idx_work_order_sn_order (work_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS repair_order (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  order_no VARCHAR(60) NOT NULL UNIQUE,
  robot_id BIGINT NOT NULL,
  defect_id BIGINT,
  description VARCHAR(1000) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  resolution VARCHAR(1000),
  created_by VARCHAR(60) NOT NULL,
  closed_by VARCHAR(60),
  closed_at VARCHAR(40),
  created_at VARCHAR(40) NOT NULL,
  KEY idx_repair_robot (robot_id),
  KEY idx_repair_defect (defect_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS robot (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  sn VARCHAR(80) NOT NULL UNIQUE,
  order_id BIGINT NOT NULL,
  configuration_version BIGINT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'BUILDING',
  force_released BOOLEAN NOT NULL DEFAULT FALSE,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_robot_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS component_material (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  material_code VARCHAR(80) NOT NULL UNIQUE,
  requires_serial BOOLEAN NOT NULL,
  created_at VARCHAR(40) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS component (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  sn VARCHAR(80) UNIQUE,
  batch_no VARCHAR(80) NOT NULL,
  material_code VARCHAR(80) NOT NULL,
  hardware_revision VARCHAR(40),
  state VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE',
  created_at VARCHAR(40) NOT NULL,
  KEY idx_component_material (material_code),
  KEY idx_component_state (state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS assembly (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  robot_id BIGINT NOT NULL,
  component_id BIGINT NOT NULL,
  repair_order_id BIGINT,
  position VARCHAR(80) NOT NULL,
  installed_by VARCHAR(60) NOT NULL,
  installed_at VARCHAR(40) NOT NULL,
  removed_at VARCHAR(40),
  remove_reason VARCHAR(500),
  KEY idx_assembly_robot_position (robot_id, position),
  KEY idx_assembly_component (component_id),
  KEY idx_assembly_repair (repair_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS repair_part (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  repair_order_id BIGINT NOT NULL,
  robot_id BIGINT NOT NULL,
  position VARCHAR(80) NOT NULL,
  component_id BIGINT NOT NULL,
  replaced_component_id BIGINT,
  created_at VARCHAR(40) NOT NULL,
  UNIQUE KEY uq_repair_part (repair_order_id, component_id),
  KEY idx_repair_part_robot (robot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS config_record (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  robot_id BIGINT NOT NULL,
  kind VARCHAR(20) NOT NULL,
  name VARCHAR(100) NOT NULL,
  config_value TEXT NOT NULL,
  software_spec_id BIGINT,
  requires_recalibration BOOLEAN NOT NULL DEFAULT FALSE,
  configuration_version BIGINT NOT NULL,
  actor VARCHAR(60) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_config_robot (robot_id, configuration_version),
  KEY idx_config_software (software_spec_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS test_run (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  event_id VARCHAR(80) NOT NULL UNIQUE,
  robot_id BIGINT NOT NULL,
  spec_id BIGINT NOT NULL,
  configuration_version BIGINT NOT NULL,
  measured_value DECIMAL(30,12) NOT NULL,
  passed BOOLEAN NOT NULL,
  actor VARCHAR(60) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_test_robot (robot_id, configuration_version, spec_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS inspection_run (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  robot_id BIGINT NOT NULL,
  spec_id BIGINT NOT NULL,
  configuration_version BIGINT NOT NULL,
  passed BOOLEAN NOT NULL,
  note VARCHAR(1000),
  actor VARCHAR(60) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_inspection_robot (robot_id, configuration_version, spec_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS defect (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  robot_id BIGINT NOT NULL,
  description VARCHAR(1000) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  resolution VARCHAR(1000),
  opened_by VARCHAR(60) NOT NULL,
  closed_by VARCHAR(60),
  created_at VARCHAR(40) NOT NULL,
  closed_at VARCHAR(40),
  KEY idx_defect_robot (robot_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS release_record (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  robot_id BIGINT NOT NULL,
  configuration_version BIGINT NOT NULL,
  approved_by VARCHAR(60) NOT NULL,
  forced BOOLEAN NOT NULL DEFAULT FALSE,
  note VARCHAR(1000) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_release_robot (robot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS attachment (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  robot_id BIGINT NOT NULL,
  filename VARCHAR(200) NOT NULL,
  content_type VARCHAR(120) NOT NULL,
  byte_size BIGINT NOT NULL,
  sha256 CHAR(64) NOT NULL,
  file_token VARCHAR(120),
  file LONGBLOB NOT NULL,
  uploaded_by VARCHAR(60) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_attachment_robot (robot_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS audit_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  actor VARCHAR(60) NOT NULL,
  action VARCHAR(80) NOT NULL,
  entity VARCHAR(100) NOT NULL,
  details TEXT NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  KEY idx_audit_created (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS erp_outbox (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  event_id CHAR(36) NOT NULL UNIQUE,
  event_type VARCHAR(80) NOT NULL,
  payload TEXT NOT NULL,
  state VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  external_document_no VARCHAR(100),
  created_at VARCHAR(40) NOT NULL,
  acknowledged_at VARCHAR(40)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
