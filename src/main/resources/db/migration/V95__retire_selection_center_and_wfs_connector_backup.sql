-- Remove stopped connector snapshots only from workspaces already served by a current MCP snapshot.
-- DISTINCT forces the workspace list to be materialized before the same table is modified.
DELETE FROM wm_ads_shipment_record
 WHERE source_type = 'PROJECT_CONNECTOR'
   AND current_version = FALSE
   AND workspace_id IN (
       SELECT workspace_id
         FROM (
             SELECT DISTINCT workspace_id
               FROM wm_ads_shipment_record
              WHERE source_type = 'LINGXING_MCP' AND current_version = TRUE
         ) AS mcp_workspaces
   );

-- Selection Center is retired. Drop child tables before the tables they reference.
DROP TABLE IF EXISTS wm_selection_daily_result;
DROP TABLE IF EXISTS wm_selection_watch;
DROP TABLE IF EXISTS wm_selection_sku_snapshot;
DROP TABLE IF EXISTS wm_selection_style_snapshot;
DROP TABLE IF EXISTS wm_selection_day;
DROP TABLE IF EXISTS wm_selection_run;
DROP TABLE IF EXISTS wm_selection_style;
DROP TABLE IF EXISTS wm_selection_monitor;
