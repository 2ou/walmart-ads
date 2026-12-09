package com.ai.walmartads.wfs;

import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspacePrincipal;
import com.ai.walmartads.workspace.WorkspaceSqlGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WfsFeeDiagnosisServiceTest {

    private final WorkspaceSqlGuard guard = new WorkspaceSqlGuard();

    @AfterEach
    void clearContext() {
        WorkspaceContext.clear();
    }

    @Test
    void apparelFeeLadderMatchesEmpiricalDunnageCutoff() {
        // <= 0.75 lb unit weight (+0.25 lb dunnage = <= 1.00 lb) -> $3.95
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(0.75 + 0.25)).isEqualTo(3.95);
        // 0.76 lb unit weight (+0.25 lb = 1.01 lb) -> $5.45 (+$1.50 jump!)
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(0.76 + 0.25)).isEqualTo(5.45);
        // 1.75 lb unit weight (+0.25 lb = 2.00 lb) -> $5.45
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(1.75 + 0.25)).isEqualTo(5.45);
        // 1.76 lb unit weight (+0.25 lb = 2.01 lb) -> $5.95
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(1.76 + 0.25)).isEqualTo(5.95);
        // 2.75 lb -> $5.95, 2.76 lb -> $6.25
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(2.75 + 0.25)).isEqualTo(5.95);
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(2.76 + 0.25)).isEqualTo(6.25);
        // > 4 lb adds $0.40 per lb
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(4.50)).isEqualTo(6.65);
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(5.29)).isEqualTo(7.05);
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(6.16)).isEqualTo(7.45);
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(10.83)).isEqualTo(9.05);
        assertThat(WfsFeeDiagnosisService.apparelFeeForBillWeight(11.97)).isEqualTo(9.45);
    }

    @Test
    void workspaceSqlGuardScopesDiagnosisActionTable() {
        WorkspaceContext.set(new WorkspacePrincipal(5L, "pinksir", "ACTIVE", "store", "Store", null, false, 1L));
        String selectSql = guard.rewrite("SELECT sku, action_status FROM wm_ads_wfs_fee_diagnosis_action");
        assertThat(selectSql).contains("(select * from wm_ads_wfs_fee_diagnosis_action where workspace_id = 5)");

        String upsertSql = guard.rewrite("""
                INSERT INTO wm_ads_wfs_fee_diagnosis_action (sku, action_status)
                VALUES (?, ?)
                ON DUPLICATE KEY UPDATE action_status = VALUES(action_status)
                """);
        assertThat(upsertSql).contains("(workspace_id, sku, action_status) values (5, ?, ?)");
    }
}
