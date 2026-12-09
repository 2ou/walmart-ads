-- WFS 配送费诊断：SKU 级人工处置与申诉追赔跟踪表
CREATE TABLE wm_ads_wfs_fee_diagnosis_action (
    id BIGINT NOT NULL AUTO_INCREMENT,
    workspace_id BIGINT NOT NULL,
    sku VARCHAR(180) NOT NULL,
    parent_sku VARCHAR(80) NULL,
    action_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    case_id VARCHAR(120) NULL,
    actual_weight_g DECIMAL(10, 2) NULL,
    reimbursed_usd DECIMAL(12, 2) NULL,
    note VARCHAR(2000) NULL,
    updated_by VARCHAR(64) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_wfs_fee_diag_action_sku (workspace_id, sku),
    KEY idx_wfs_fee_diag_action_status (workspace_id, action_status),
    KEY idx_wfs_fee_diag_action_parent (workspace_id, parent_sku)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='WFS 配送费诊断 SKU 级人工处置状态、实称克重、Case 申诉与追赔记录';
