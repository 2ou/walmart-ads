-- Read the recent audit queue directly; avoid sorting every legacy row and fetching its large payload.
CREATE INDEX idx_unassigned_workspace_status_seen
    ON wm_ads_workspace_unassigned_record (workspace_id, status, last_seen_at, created_at, id);
