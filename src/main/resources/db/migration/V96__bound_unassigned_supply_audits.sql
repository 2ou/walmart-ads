-- Legacy audit rows remain intact. A nullable digest is only set on newly observed cases.
ALTER TABLE wm_ads_workspace_unassigned_record
    ADD COLUMN dedupe_key CHAR(64) NULL,
    ADD COLUMN last_seen_at DATETIME(6) NULL,
    ADD COLUMN seen_count BIGINT NOT NULL DEFAULT 1,
    ADD UNIQUE KEY uk_unassigned_workspace_source_key (workspace_id, source_type, dedupe_key);

ALTER TABLE wm_ads_supply_chain_sync_log
    ADD COLUMN other_workspaces_filtered INT NOT NULL DEFAULT 0,
    ADD COLUMN unresolved_filtered INT NOT NULL DEFAULT 0;
