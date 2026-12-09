package com.ai.walmartads.finance;

import com.ai.walmartads.product.application.RefundRateService;
import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspacePrincipal;
import com.ai.walmartads.workspace.WorkspaceSqlGuard;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class FinanceModuleTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        WorkspaceContext.clear();
    }

    @Test
    void filtersCandidatesAndSortsChronologically() {
        assertThat(FinanceWorkbookParser.isProfitCandidate("2026年10月份沃尔玛利润表新 -示例公司.xlsx")).isTrue();
        assertThat(FinanceWorkbookParser.isProfitCandidate("2024年09月沃尔玛OTHER-US利润表模板.xlsx")).isTrue();
        assertThat(FinanceWorkbookParser.isProfitCandidate("2026年4月份LAB沃尔玛广告数据分析报告.xlsx")).isFalse();
        assertThat(FinanceWorkbookParser.isProfitCandidate("沃尔玛下载报表-格式路径2025.07.02.xlsx")).isFalse();
        assertThat(FinanceWorkbookParser.isProfitCandidate("~$2026年10月份沃尔玛利润表新 -示例公司.xlsx")).isFalse();

        var sep = FinanceWorkbookParser.extractFileYearMonth("2026年9月份沃尔玛利润表新 -示例公司.xlsx").orElseThrow();
        var oct = FinanceWorkbookParser.extractFileYearMonth("2026年10月份沃尔玛利润表新 -示例公司.xlsx").orElseThrow();
        assertThat(sep.compareTo(oct)).isLessThan(0);
    }

    @Test
    void scopesAllFinanceTablesInWorkspaceSqlGuard() {
        WorkspaceSqlGuard guard = new WorkspaceSqlGuard();
        WorkspaceContext.set(new WorkspacePrincipal(1L, "示例店铺", "ACTIVE", "110", "示例店铺", "LAB", true, 1L));

        assertThat(guard.rewrite("select * from wm_ads_finance_store_monthly order by report_month"))
                .contains("from (select * from wm_ads_finance_store_monthly where workspace_id = 1) as wm_ads_finance_store_monthly");
        assertThat(guard.rewrite("select * from wm_ads_finance_style_monthly where parent_sku = ?"))
                .contains("from (select * from wm_ads_finance_style_monthly where workspace_id = 1) as wm_ads_finance_style_monthly");
        assertThat(guard.rewrite("select * from wm_ads_finance_import_batch"))
                .contains("from (select * from wm_ads_finance_import_batch where workspace_id = 1) as wm_ads_finance_import_batch");
    }

    @Test
    void parsesNormalizesImportsAndQueriesEndToEnd() throws Exception {
        // Create a realistic Era 3 LAB workbook covering 2026-09 (store only) & 2026-10 (store + styles, including return cost reversal)
        Path file = tempDir.resolve("2026年10月份沃尔玛利润表新 -示例公司.xlsx");
        createSampleEra3Workbook(file);

        // A different account's valid workbook passes the filename filter but must not be imported.
        Files.writeString(tempDir.resolve("2026年4月份LAB沃尔玛广告数据分析报告.xlsx"), "ignored");
        try (XSSFWorkbook other = new XSSFWorkbook();
             var out = Files.newOutputStream(tempDir.resolve("2024年09月沃尔玛OTHER-US利润表模板.xlsx"))) {
            XSSFSheet sheet = other.createSheet("Walmart-利润表");
            sheet.createRow(0).createCell(0).setCellValue("OTHER-US Walmart 利润表");
            sheet.createRow(1).createCell(1).setCellValue("9月");
            XSSFRow sales = sheet.createRow(2);
            sales.createCell(0).setCellValue("销售收入");
            sales.createCell(1).setCellValue(50000);
            other.write(out);
        }

        String jdbcUrl = "jdbc:h2:mem:fin_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        SingleConnectionDataSource ds = new SingleConnectionDataSource(jdbcUrl, "sa", "", true);
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            createFinanceWorkspaceTable(jdbc);
            String ddl = new ClassPathResource("db/migration/V90__finance_profit.sql")
                    .getContentAsString(StandardCharsets.UTF_8)
                    .replaceAll("(?m)^--.*$", "");
            for (String stmt : ddl.split(";")) {
                String trimmed = stmt.trim();
                if (!trimmed.isEmpty()) {
                    jdbc.execute(trimmed);
                }
            }

            FinanceImportService importService = new FinanceImportService(
                    jdbc,
                    new FinanceWorkbookParser(),
                    new DataSourceTransactionManager(ds)
            );
            FinanceImportService.DirectoryImportResult result = importService.importDirectory(tempDir, 1L);

            assertThat(result.filesImported()).isEqualTo(1);
            assertThat(result.filesSkipped()).isEqualTo(1);
            assertThat(result.accountCode()).isEqualTo("LAB-US");
            assertThat(result.storeMonthsTotal()).isEqualTo(2);
            assertThat(result.styleMonthsTotal()).isEqualTo(1);
            assertThat(result.styleRowsTotal()).isEqualTo(2);
            assertThat(result.missingStyleMonths()).containsExactly("2026-09");

            jdbc.update("update wm_ads_workspace set store_abbreviation = 'RENAMED' where id = 1");
            assertThat(importService.importDirectory(tempDir, 1L).accountCode()).isEqualTo("LAB-US");
            assertThatThrownBy(() -> importService.importDirectory(tempDir, 1L, "OTHER-US"))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已有财务账表不一致");

            // Verify analytics queries
            FinanceAnalyticsService analytics = new FinanceAnalyticsService(jdbc);
            FinanceAnalyticsService.OverviewPayload latest = analytics.overview(null, null);
            assertThat(latest.meta().selectedStartMonth()).isEqualTo("2026-10");
            assertThat(latest.meta().selectedSettlementPeriod()).isEqualTo("9.20-10.17");
            assertThat(latest.kpi().salesRevenueUsd()).isEqualByComparingTo("1000.00");
            assertThat(latest.kpi().purchaseCostCny()).isEqualByComparingTo("1980.00");
            assertThat(latest.kpi().firstLegFreightCny()).isEqualByComparingTo("495.00");
            assertThat(latest.kpi().offsiteFeeCny()).isEqualByComparingTo("100.00");
            assertThat(latest.kpi().grossProfitCny()).isEqualByComparingTo("792.55");
            assertThat(latest.previousKpi()).isNotNull();
            assertThat(latest.previousKpi().salesRevenueUsd()).isEqualByComparingTo("800.00");

            // Check clearance return cost reversal preserved on LAB1002
            assertThat(latest.styles()).hasSize(2);
            var clearance = latest.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1002"))
                    .findFirst().orElseThrow();
            assertThat(clearance.purchaseCostCny()).isEqualByComparingTo("-20.00");
            assertThat(clearance.firstLegCostCny()).isEqualByComparingTo("-5.00");
            assertThat(clearance.profitCny()).isEqualByComparingTo("25.00");

            // Check missing style month view
            FinanceAnalyticsService.OverviewPayload sepView = analytics.overview("2026-09", "2026-09");
            assertThat(sepView.meta().missingStyleMonthsInRange()).containsExactly("2026-09");
            assertThat(sepView.styles()).isEmpty();

            // Check style detail drawer payload
            FinanceAnalyticsService.StyleDetailPayload detail = analytics.styleDetail("LAB1001");
            assertThat(detail.parentSku()).isEqualTo("LAB1001");
            assertThat(detail.category()).isEqualTo("睡衣套装");
            assertThat(detail.lifetime().profitCny()).isEqualByComparingTo("767.55");
            assertThat(detail.months()).hasSize(1);
        } finally {
            ds.destroy();
        }
    }

    @Test
    void mergesManualLifecycleClearanceIntoFinanceViews() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.execute("""
                    create table wm_ads_parent_lifecycle (
                        workspace_id bigint not null,
                        parent_sku varchar(180) not null,
                        replenishment_mode varchar(20) not null,
                        season_type varchar(20) not null,
                        updated_at timestamp not null,
                        primary key (workspace_id, parent_sku)
                    )""");
            jdbc.update("""
                    insert into wm_ads_parent_lifecycle
                        (workspace_id, parent_sku, replenishment_mode, season_type, updated_at)
                    values (1, 'LAB1001', 'CLEARANCE', 'SEASONAL', current_timestamp)
                    """);
            WorkspaceContext.set(new WorkspacePrincipal(1L, "示例店铺", "ACTIVE", "110", "示例店铺", "LAB", true, 1L));

            FinanceAnalyticsService analytics = new FinanceAnalyticsService(jdbc);
            var overview = analytics.overview("2026-10", "2026-10", false, null, null, null, null);
            var manual = overview.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1001"))
                    .findFirst().orElseThrow();
            assertThat(manual.clearance()).isTrue();
            assertThat(manual.manualClearance()).isTrue();
            assertThat(overview.filterOptions().statuses()).contains("清算");

            var financeClearance = overview.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1002"))
                    .findFirst().orElseThrow();
            assertThat(financeClearance.clearance()).isTrue();
            assertThat(financeClearance.manualClearance()).isFalse();

            var detail = analytics.styleDetail("LAB1001", false);
            assertThat(detail.clearance()).isTrue();
            assertThat(detail.manualClearance()).isTrue();

            jdbc.update("update wm_ads_parent_lifecycle set replenishment_mode = 'NORMAL' where parent_sku = 'LAB1001'");
            var after = analytics.overview("2026-10", "2026-10", false, null, null, null, null);
            var cleared = after.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1001"))
                    .findFirst().orElseThrow();
            assertThat(cleared.clearance()).isFalse();
            assertThat(cleared.manualClearance()).isFalse();
        } finally {
            ds.destroy();
        }
    }

    @Test
    void estimatesSubsequentCompletedAndInProgressCyclesFromLiveTables() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            FinanceAnalyticsService analytics = new FinanceAnalyticsService(new JdbcTemplate(ds));

            // Default overview lands on latest finalized month (2026-10) but exposes 2026-11 & 2026-12 estimates on timeline
            var defaultView = analytics.overview(null, null);
            assertThat(defaultView.meta().selectedStartMonth()).isEqualTo("2026-10");
            assertThat(defaultView.meta().estimatedMonths()).containsExactly("2026-11", "2026-12");
            assertThat(defaultView.monthlyTrend()).hasSize(4); // 2026-09, 2026-10, 2026-11(est), 2026-12(in-progress)

            // Query 2026-11 estimated cycle with exchange rate & offsite fee override
            var nov = analytics.overview("2026-11", "2026-11", true, null, null,
                    new BigDecimal("7.0000"), new BigDecimal("500.00"));
            assertThat(nov.meta().selectedAllEstimate()).isTrue();
            assertThat(nov.meta().estimateContext().stage()).isEqualTo(FinanceEstimateService.STAGE_COMPLETED);
            assertThat(nov.meta().estimateContext().periodStart()).isEqualTo("2026-10-18");
            assertThat(nov.meta().estimateContext().periodEnd()).isEqualTo("2026-11-14");
            assertThat(nov.kpi().salesQty()).isEqualTo(120);
            assertThat(nov.kpi().salesRevenueUsd()).isEqualByComparingTo("2160.00");
            assertThat(nov.kpi().adSpendUsd()).isEqualByComparingTo("-80.00");
            assertThat(nov.kpi().offsiteFeeCny()).isEqualByComparingTo("500.00");
            assertThat(nov.styles()).hasSize(2);
            var newSku = nov.styles().stream().filter(s -> s.parentSku().equals("LAB1003")).findFirst().orElseThrow();
            assertThat(newSku.costBasis()).isEqualTo("PROFIT_ASSUMPTION");
            assertThat(newSku.refundQty()).isEqualTo(3);
            assertThat(newSku.refundUsd()).isEqualByComparingTo("-54.00");
            var knownSku = nov.styles().stream().filter(s -> s.parentSku().equals("LAB1001")).findFirst().orElseThrow();
            assertThat(knownSku.refundUsd()).isEqualByComparingTo("-180.00");

            // Query 2026-12 in-progress cycle
            var dec = analytics.overview("2026-12", "2026-12", true, null, null, null, null);
            assertThat(dec.meta().estimateContext().stage()).isEqualTo(FinanceEstimateService.STAGE_IN_PROGRESS);
            assertThat(dec.meta().estimateContext().elapsedDays()).isEqualTo(5);
            assertThat(dec.meta().estimateContext().latestOrderDate()).isEqualTo("2026-11-19");
            assertThat(dec.kpi().salesQty()).isEqualTo(30);

            // Style detail drawer appends estimated months while keeping lifetime strictly finalized
            var detail = analytics.styleDetail("LAB1001");
            assertThat(detail.lifetime().finalizedOnly()).isTrue();
            assertThat(detail.lifetime().monthsActive()).isEqualTo(1);
            assertThat(detail.lifetime().estimatedMonthsCount()).isEqualTo(2);
            assertThat(detail.months()).hasSize(3);
            assertThat(detail.months().get(1).estimated()).isTrue();
            assertThat(detail.months().get(2).estimateStage()).isEqualTo(FinanceEstimateService.STAGE_IN_PROGRESS);

            // Disabling includeEstimate hides estimated cycles completely (both overview and style detail drawer)
            var noEst = analytics.overview("2026-10", "2026-10", false, null, null, null, null);
            assertThat(noEst.meta().estimatedMonths()).isEmpty();
            assertThat(noEst.monthlyTrend()).hasSize(2);
            var detailNoEst = analytics.styleDetail("LAB1001", false);
            assertThat(detailNoEst.months()).hasSize(1);
            assertThat(detailNoEst.lifetime().estimatedMonthsCount()).isZero();
        } finally {
            ds.destroy();
        }
    }

    @Test
    void sharesNonOverlappingCustomEstimateBetweenOverviewAndStyleDetail() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            FinanceAnalyticsService analytics = new FinanceAnalyticsService(jdbc);
            // Keep the closed October statement and clamp the estimate to available sales without repeating December.
            LocalDate customStart = LocalDate.of(2026, 10, 10);
            LocalDate customEnd = LocalDate.of(2026, 11, 25);
            BigDecimal customFx = new BigDecimal("7.2000");
            BigDecimal customOffsite = new BigDecimal("270.00");
            var custom = analytics.overview("2026-11", "2026-11", true, customStart, customEnd,
                    customFx, customOffsite);
            assertThat(custom.meta().estimatedMonths()).containsExactly("2026-11");
            assertThat(custom.meta().estimateContext().periodStart()).isEqualTo("2026-10-18");
            assertThat(custom.meta().estimateContext().periodEnd()).isEqualTo("2026-11-19");
            assertThat(custom.kpi().salesQty()).isEqualTo(150);
            assertThat(custom.kpi().salesRevenueUsd()).isEqualByComparingTo("2700.00");
            assertThat(custom.kpi().offsiteFeeCny()).isEqualByComparingTo("270.00");

            var customStyle = custom.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1001"))
                    .findFirst().orElseThrow();
            var customDetail = analytics.styleDetail("LAB1001", true, "2026-11", customStart, customEnd,
                    customFx, customOffsite);
            assertThat(customDetail.months()).extracting(FinanceAnalyticsService.StyleMonthDetail::month)
                    .containsExactly("2026-10", "2026-11");
            var customMonth = customDetail.months().getLast();
            assertThat(customMonth.settlementPeriod()).isEqualTo(custom.meta().selectedSettlementPeriod());
            assertThat(customMonth.exchangeRate()).isEqualByComparingTo("7.2000");
            assertThat(customMonth.salesRevenueUsd()).isEqualByComparingTo(customStyle.salesRevenueUsd());
            assertThat(customMonth.salesQty()).isEqualTo(customStyle.salesQty());
            assertThat(customMonth.offsiteFeeCny()).isEqualByComparingTo(customStyle.offsiteFeeCny());
            assertThat(customMonth.profitCny()).isEqualByComparingTo(customStyle.profitCny());

            jdbc.update("""
                    insert into wm_ads_order_record_valid values
                        (1, 1, date '2026-11-24', 'LAB1001-M-WFS', 'LAB1001', 2, 18.00)
                    """);
            var withTail = analytics.overview("2026-11", "2026-11", true,
                    customStart, LocalDate.of(2026, 11, 19), customFx, customOffsite);
            assertThat(withTail.meta().estimatedMonths()).containsExactly("2026-11", "2026-12");
            var december = withTail.meta().availableMonths().stream()
                    .filter(month -> month.month().equals("2026-12"))
                    .findFirst().orElseThrow();
            assertThat(december.settlementPeriod()).contains("11.20-11.24");
            assertThat(withTail.kpi().salesQty()).isEqualTo(150);
        } finally {
            ds.destroy();
        }
    }

    @Test
    void limitsWfsTransactionsAndStorageToEstimateDatesIncludingStorageOnlyStyles() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            FinanceAnalyticsService analytics = new FinanceAnalyticsService(jdbc);
            // An overlapping WFS bill must only contribute transactions inside the estimate period.
            // Storage is spread across bill days and includes styles with no orders or ads.
            jdbc.execute("""
                    create table wm_ads_wfs_fulfillment_fee (
                        id bigint primary key,
                        workspace_id bigint not null,
                        period_start date not null,
                        period_end date not null,
                        txn_date date,
                        txn_at timestamp,
                        transaction_type varchar(80),
                        sku varchar(180),
                        parent_sku varchar(80),
                        qty decimal(18,4),
                        net_payable decimal(14,4),
                        imported_at timestamp not null default current_timestamp
                    )""");
            jdbc.execute("""
                    create table wm_ads_wfs_storage_fee (
                        id bigint primary key,
                        workspace_id bigint not null,
                        period_start date not null,
                        period_end date not null,
                        sku varchar(180),
                        parent_sku varchar(80),
                        days_in_period int,
                        final_storage_fee decimal(14,4),
                        imported_at timestamp not null default current_timestamp
                    )""");
            jdbc.update("""
                    insert into wm_ads_wfs_fulfillment_fee
                        (id, workspace_id, period_start, period_end, txn_date, transaction_type, sku, parent_sku, qty, net_payable)
                    values
                        (1, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'FulfillmentFee', 'LAB1001-M-WFS', 'LAB1001', 30, 17.25),
                        (2, 1, date '2026-11-16', date '2026-11-22', date '2026-11-21',
                         'FulfillmentFee', 'LAB1001-M-WFS', 'LAB1001', 1, 900.00),
                        (3, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'LostInventory', 'LAB1001-M-WFS', 'LAB1001', 1, -1.00),
                        (4, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'Refund', 'LAB1001-M-WFS', 'LAB1001', 1, -2.00),
                        (5, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'InventoryDisposalOrder', 'LAB1001-M-WFS', 'LAB1001', 1, 0.50),
                        (6, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'StorageFee', 'LAB1001-M-WFS', 'LAB1001', 1, 9.00),
                        (7, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'DiscountAdjustment', 'LAB1001-M-WFS', 'LAB1001', 1, -1.25),
                        (8, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'DamageInWarehouse', 'LAB1001-M-WFS', 'LAB1001', 1, -0.50),
                        (9, 1, date '2026-11-16', date '2026-11-22', date '2026-11-19',
                         'MiscWfsCredit', 'LAB1001-M-WFS', 'LAB1001', 1, -0.75)
                    """);
            jdbc.update("""
                    insert into wm_ads_wfs_storage_fee
                        (id, workspace_id, period_start, period_end, sku, parent_sku, days_in_period, final_storage_fee)
                    values
                        (1, 1, date '2026-11-16', date '2026-11-22', 'LAB1004-L-WFS', 'LAB1004', 7, 21.00)
                    """);
            var withWfs = analytics.overview("2026-12", "2026-12", true,
                    LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 19), null, null);
            assertThat(withWfs.meta().estimateContext().wfsCoveredDays()).isEqualTo(2);
            assertThat(withWfs.meta().estimateContext().storageCoveredDays()).isEqualTo(2);
            assertThat(withWfs.meta().estimateContext().wfsCoveredThrough()).isEqualTo("2026-11-22");
            assertThat(withWfs.meta().estimateContext().storageCoveredThrough()).isEqualTo("2026-11-22");
            // FulfillmentFee (17.25) + DiscountAdjustment (-1.25) = 16.00 net WFS fee
            assertThat(withWfs.kpi().wfsFeeUsd()).isEqualByComparingTo("-16.00");
            assertThat(withWfs.kpi().storageFeeUsd()).isEqualByComparingTo("-6.00");
            // LostInventory (-1.00) + Refund (-2.00) + DamageInWarehouse (-0.50) = +3.50 reimbursement
            assertThat(withWfs.kpi().inventoryReimbursementUsd()).isEqualByComparingTo("3.50");
            assertThat(withWfs.kpi().inventoryDisposalUsd()).isEqualByComparingTo("-0.50");
            assertThat(withWfs.kpi().otherPlatformFeeUsd()).isEqualByComparingTo("0.75");
            assertThat(withWfs.meta().estimateContext().operatingProfitCny()).isEqualByComparingTo(
                    withWfs.kpi().grossProfitCny()
                            .subtract(new BigDecimal("3.50").multiply(withWfs.kpi().avgExchangeRate()))
                            .setScale(2, java.math.RoundingMode.HALF_UP));
            var storageOnly = withWfs.styles().stream().filter(s -> s.parentSku().equals("LAB1004"))
                    .findFirst().orElseThrow();
            assertThat(storageOnly.salesQty()).isZero();
            assertThat(storageOnly.storageFeeUsd()).isEqualByComparingTo("-6.00");

            var partial = analytics.overview("2026-12", "2026-12", true,
                    LocalDate.of(2026, 11, 15), LocalDate.of(2026, 11, 19), null, null);
            assertThat(partial.meta().estimateContext().wfsCoveredDays()).isEqualTo(4);
            assertThat(partial.meta().estimateContext().storageCoveredDays()).isEqualTo(4);
            assertThat(partial.kpi().storageFeeUsd()).isEqualByComparingTo("-12.00");

            LocalDate noSalesDate = LocalDate.of(2026, 11, 17);
            var storageOnlyDay = analytics.overview("2026-12", "2026-12", true, noSalesDate, noSalesDate, null, null);
            assertThat(storageOnlyDay.meta().selectedAllEstimate()).isTrue();
            assertThat(storageOnlyDay.kpi().salesQty()).isZero();
            assertThat(storageOnlyDay.kpi().storageFeeUsd()).isEqualByComparingTo("-3.00");
        } finally {
            ds.destroy();
        }
    }

    @Test
    void appliesConfirmedCommissionOnlyAtTheEligibleItemPriceAndDate() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.execute(new ClassPathResource("db/migration/V94__finance_commission_rules.sql")
                    .getContentAsString(StandardCharsets.UTF_8));
            jdbc.execute("""
                    create table wm_ads_product_record (
                        workspace_id bigint not null,
                        sku varchar(180) not null,
                        parent_sku varchar(80),
                        product_id varchar(80),
                        current_version boolean,
                        delivery_fee decimal(18,6)
                    )""");
            jdbc.update("""
                    insert into wm_ads_product_record values
                        (1, 'LAB1005-GRAY-L-WFS', 'LAB1005', '10000001', true, 4.95),
                        (1, 'LAB1005-BEIGE-XL-WFS', 'LAB1005', '10000002', true, 4.95)
                    """);
            jdbc.update("""
                    insert into wm_ads_finance_commission_rule
                        (workspace_id, item_id, start_date, end_date, maximum_price_usd, rate)
                    values
                        (1, '10000001', date '2026-11-17', date '2026-11-17', 13.50, 0.03),
                        (2, '10000002', date '2026-11-17', date '2026-11-17', 13.50, 0.03)
                    """);
            jdbc.update("insert into wm_ads_profit_assumption values (1, 'LAB1005', 28.0, 6.0, 4.95, 0.15, true)");
            jdbc.update("""
                    insert into wm_ads_order_record_valid values
                        (1, 1, date '2026-11-17', 'LAB1005-GRAY-L-WFS', 'LAB1005', 2, 13.50),
                        (1, 1, date '2026-11-17', 'LAB1005-BEIGE-XL-WFS', 'LAB1005', 1, 13.50),
                        (1, 1, date '2026-11-17', 'LAB1005-GRAY-L-WFS', 'LAB1005', 1, 13.51),
                        (1, 1, date '2026-11-18', 'LAB1005-GRAY-L-WFS', 'LAB1005', 1, 13.50)
                    """);
            WorkspaceContext.set(new WorkspacePrincipal(1L, "示例店铺", "ACTIVE", "110", "示例店铺", "LAB", true, 1L));

            var style = new FinanceAnalyticsService(jdbc).overview("2026-12", "2026-12").styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1005"))
                    .findFirst().orElseThrow();
            // Two eligible units at $0.41, three at $0.68, then a 15% expected refund.
            assertThat(style.salesQty()).isEqualTo(5);
            assertThat(style.commissionUsd()).isEqualByComparingTo("-2.43");

            jdbc.update("insert into wm_ads_workspace (id) values (2)");
            var rules = new FinanceCommissionRuleService(jdbc);
            LocalDate day = LocalDate.of(2026, 11, 17);
            var updated = rules.save(List.of(new FinanceCommissionRuleService.RuleInput(
                    "10000001", day, day, new BigDecimal("13.50"), new BigDecimal("0.035"))));
            assertThat(updated).singleElement().satisfies(rule -> {
                assertThat(rule.itemId()).isEqualTo("10000001");
                assertThat(rule.rate()).isEqualByComparingTo("0.035");
            });
            assertThatThrownBy(() -> rules.save(List.of(new FinanceCommissionRuleService.RuleInput(
                    "10000001", day, day.plusDays(1), new BigDecimal("13.50"), new BigDecimal("0.03")))))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("重叠");
            assertThatThrownBy(() -> rules.save(List.of(new FinanceCommissionRuleService.RuleInput(
                    "99999999", day, day, new BigDecimal("13.50"), new BigDecimal("0.03")))))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("找不到");
            Long foreignId = jdbc.queryForObject(
                    "select id from wm_ads_finance_commission_rule where workspace_id = 2", Long.class);
            assertThat(rules.remove(foreignId)).hasSize(1);
            assertThat(jdbc.queryForObject(
                    "select count(*) from wm_ads_finance_commission_rule where workspace_id = 2", Integer.class))
                    .isEqualTo(1);
            assertThat(rules.remove(updated.getFirst().id())).isEmpty();
        } finally {
            ds.destroy();
        }
    }

    @Test
    void customRangeSupportsArbitraryWindowExcludesUnsettledAdDaysAndReconcilesDailyTotals() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            // Order inside an already-finalized October billing cycle (before 2026-10-17)
            jdbc.update("""
                    insert into wm_ads_order_record_valid values
                        (1, 1, date '2026-10-10', 'LAB1001-M-WFS', 'LAB1001', 10, 20.00)
                    """);
            jdbc.update("insert into wm_ads_dashboard_ad_daily values (1, date '2026-10-10', 15.00)");
            jdbc.update("insert into wm_ads_dashboard_ad_sku_daily values (1, date '2026-10-10', 'LAB1001', 15.00)");

            FinanceAnalyticsService service = new FinanceAnalyticsService(jdbc);

            // 1. Span overlapping finalized October cycle + pending November cycle, with onlySettledAdDays=true.
            // Latest settled ad date is 2026-11-18, so 2026-11-19 (30 units) must be auto-excluded.
            FinanceAnalyticsService.CustomRangePayload settled = service.customRange(
                    LocalDate.of(2026, 10, 10),
                    LocalDate.of(2026, 11, 19),
                    true,
                    false,
                    null,
                    new BigDecimal("7.0000"),
                    new BigDecimal("100.00")
            );
            assertThat(settled.meta().effectiveStartDate()).isEqualTo("2026-10-10");
            assertThat(settled.meta().effectiveEndDate()).isEqualTo("2026-11-18");
            assertThat(settled.meta().requestedDays()).isEqualTo(41);
            assertThat(settled.meta().effectiveDays()).isEqualTo(40);
            assertThat(settled.meta().excludedUnsettledAdDays()).isEqualTo(1);
            assertThat(settled.meta().exchangeRateUsed()).isEqualByComparingTo("7.0000");
            assertThat(settled.meta().offsiteFeeCnyUsed()).isEqualByComparingTo("100.00");

            // Included orders: 10 (Oct 10) + 100 (Oct 25) + 20 (Nov 10) = 130 units
            assertThat(settled.kpi()).isNotNull();
            assertThat(settled.kpi().salesQty()).isEqualTo(130);
            assertThat(settled.kpi().salesRevenueUsd()).isEqualByComparingTo("2360.00");
            assertThat(settled.kpi().adSpendUsd()).isEqualByComparingTo("-115.00");
            assertThat(settled.dailyTrend()).hasSize(40);

            int dailyQtySum = settled.dailyTrend().stream().mapToInt(FinanceAnalyticsService.DailyTrendPoint::salesQty).sum();
            BigDecimal dailyRevSum = settled.dailyTrend().stream()
                    .map(FinanceAnalyticsService.DailyTrendPoint::salesRevenueUsd)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal dailyAdSum = settled.dailyTrend().stream()
                    .map(FinanceAnalyticsService.DailyTrendPoint::adSpendUsd)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal dailyProfitSum = settled.dailyTrend().stream()
                    .map(FinanceAnalyticsService.DailyTrendPoint::grossProfitCny)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            assertThat(dailyQtySum).isEqualTo(settled.kpi().salesQty());
            assertThat(dailyRevSum).isEqualByComparingTo(settled.kpi().salesRevenueUsd());
            assertThat(dailyAdSum).isEqualByComparingTo(settled.kpi().adSpendUsd().abs());
            assertThat(dailyProfitSum).isCloseTo(settled.kpi().grossProfitCny(), within(new BigDecimal("0.50")));

            // 2. With onlySettledAdDays=false, 2026-11-19 (30 units) is included and flagged adCovered=false.
            FinanceAnalyticsService.CustomRangePayload includeUnsettled = service.customRange(
                    LocalDate.of(2026, 10, 10),
                    LocalDate.of(2026, 11, 19),
                    false,
                    false,
                    null,
                    new BigDecimal("7.0000"),
                    BigDecimal.ZERO
            );
            assertThat(includeUnsettled.meta().effectiveEndDate()).isEqualTo("2026-11-19");
            assertThat(includeUnsettled.meta().excludedUnsettledAdDays()).isEqualTo(0);
            assertThat(includeUnsettled.kpi().salesQty()).isEqualTo(160);
            assertThat(includeUnsettled.dailyTrend().getLast().date()).isEqualTo("2026-11-19");
            assertThat(includeUnsettled.dailyTrend().getLast().adCovered()).isFalse();

            // 3. Window entirely after latest settled ad date returns empty payload with reason.
            FinanceAnalyticsService.CustomRangePayload fullyExcluded = service.customRange(
                    LocalDate.of(2026, 11, 19),
                    LocalDate.of(2026, 11, 19),
                    true,
                    true,
                    null,
                    null,
                    null
            );
            assertThat(fullyExcluded.kpi()).isNull();
            assertThat(fullyExcluded.meta().effectiveDays()).isEqualTo(0);
            assertThat(fullyExcluded.meta().excludedUnsettledAdDays()).isEqualTo(1);
            assertThat(fullyExcluded.meta().emptyReason()).contains("2026-11-18");

            // 4. Invalid range guards
            assertThatThrownBy(() -> service.customRange(
                    LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 10), true, true, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不能早于");
            assertThatThrownBy(() -> service.customRange(
                    LocalDate.of(2025, 1, 1), LocalDate.of(2026, 11, 18), true, true, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("366");
        } finally {
            ds.destroy();
        }
    }

    @Test
    void customRangeFallsBackToManualRefundOnLowSample() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.update("""
                    insert into wm_ads_profit_assumption values
                        (1, 'LAB1004', 20.0, 4.0, 4.5, 0.22, false)
                    """);
            jdbc.update("""
                    insert into wm_ads_order_record_valid values
                        (1, 1, date '2026-10-25', 'LAB1004-L-WFS', 'LAB1004', 50, 20.00)
                    """);

            RefundRateService stubRefund = new RefundRateService(new NamedParameterJdbcTemplate(jdbc)) {
                @Override
                public Map<String, ParentRefundStat> statsByParent() {
                    return Map.of(
                            // Low sample (< 100 sold units): manual refund rate 0.25 should take over
                            "LAB1001", new ParentRefundStat(new BigDecimal("0.05"), 40, 2),
                            // Sufficient sample (>= 100 sold units): cumulative 0.08 should be kept
                            "LAB1004", new ParentRefundStat(new BigDecimal("0.08"), 250, 20)
                    );
                }
            };
            FinanceEstimateService estimateService = new FinanceEstimateService(
                    jdbc, stubRefund, new FinanceCommissionRuleService(jdbc));
            FinanceAnalyticsService analytics = new FinanceAnalyticsService(jdbc, estimateService);

            FinanceAnalyticsService.CustomRangePayload withFallback = analytics.customRange(
                    LocalDate.of(2026, 10, 25),
                    LocalDate.of(2026, 10, 25),
                    true,
                    true,
                    100,
                    null,
                    null
            );
            assertThat(withFallback.meta().lowSampleFallbackSkuCount()).isEqualTo(1);
            var lowSampleSku = withFallback.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1001")).findFirst().orElseThrow();
            var highSampleSku = withFallback.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1004")).findFirst().orElseThrow();
            assertThat(lowSampleSku.refundBasis()).isEqualTo("MANUAL_LOW_SAMPLE");
            assertThat(lowSampleSku.unitRefundRate()).isEqualByComparingTo("0.2500");
            assertThat(highSampleSku.refundBasis()).isEqualTo("CUMULATIVE");
            assertThat(highSampleSku.unitRefundRate()).isEqualByComparingTo("0.0800");

            FinanceAnalyticsService.CustomRangePayload withoutFallback = analytics.customRange(
                    LocalDate.of(2026, 10, 25),
                    LocalDate.of(2026, 10, 25),
                    true,
                    false,
                    100,
                    null,
                    null
            );
            assertThat(withoutFallback.meta().lowSampleFallbackSkuCount()).isEqualTo(0);
            var rawSku = withoutFallback.styles().stream()
                    .filter(s -> s.parentSku().equals("LAB1001")).findFirst().orElseThrow();
            assertThat(rawSku.refundBasis()).isEqualTo("CUMULATIVE");
            assertThat(rawSku.unitRefundRate()).isEqualByComparingTo("0.0500");
        } finally {
            ds.destroy();
        }
    }

    @Test
    void usesSellerActualReturnsZeroRecoveryAndFinanceFirstLegPriority() throws Exception {
        SingleConnectionDataSource ds = createEstimateFixture();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            // Add created_at to wm_ads_import_file for ReturnQuerySupport.ACTIVE_RETURN_CTE
            jdbc.execute("alter table wm_ads_import_file add column created_at timestamp default timestamp '2026-10-31 10:00:00'");
            jdbc.execute("""
                    create table wm_ads_sku_mapping (
                        workspace_id bigint not null,
                        item_id varchar(80),
                        sku varchar(180),
                        parent_sku varchar(80),
                        current_version boolean not null default true
                    )""");
            jdbc.execute("""
                    create table wm_ads_return_order (
                        id bigint primary key,
                        workspace_id bigint not null,
                        import_file_id bigint not null,
                        business_key varchar(180) not null,
                        report_month date not null,
                        request_date date not null,
                        item_id varchar(80),
                        parent_sku varchar(80),
                        quantity decimal(18,4) not null,
                        current_status varchar(80),
                        order_amount decimal(18,4),
                        total_refund_amount decimal(18,4),
                        refund_covered_by varchar(80)
                    )""");

            // Give LAB1001 an assumption with purchase=30.0 and rough first_leg=12.0;
            // Finance 2026-10 had 60 units with first_leg=500.0 => 8.333333/unit (must win over rough 12.0!).
            jdbc.update("update wm_ads_profit_assumption set purchase_cost = 30.0, first_leg = 12.0 where parent_sku = 'LAB1001'");

            // October monthly return report covers 2026-10-01..2026-10-31 (max request_date Oct 30 >= Oct 29 => full month).
            // Row 1: Seller RETURN_INVOICED (5 units on Oct 25) -> counted ($90 at ASP $18, comm credit $9 at 10%).
            // Row 2: Walmart-covered RETURN_INVOICED (3 units on Oct 25) -> excluded!
            // Row 3: Pending non-invoiced return (2 units on Oct 25) -> excluded!
            // Row 4: Duplicate business_key superseded by newer active file -> deduplicated!
            jdbc.update("insert into wm_ads_import_file (id, workspace_id, active, created_at) values (3, 1, true, timestamp '2026-11-05 10:00:00')");
            jdbc.update("""
                    insert into wm_ads_return_order values
                        (1, 1, 1, 'BK-1', date '2026-10-01', date '2026-10-25', 'ITEM1', 'LAB1001', 2, 'RETURN_INVOICED', 0, 38.52, 'Seller'),
                        (2, 1, 3, 'BK-1', date '2026-10-01', date '2026-10-25', 'ITEM1', 'LAB1001', 5, 'RETURN_INVOICED', 0, 96.30, 'Seller'),
                        (3, 1, 3, 'BK-2', date '2026-10-01', date '2026-10-25', 'ITEM1', 'LAB1001', 3, 'RETURN_INVOICED', 0, 57.78, 'Walmart'),
                        (4, 1, 3, 'BK-3', date '2026-10-01', date '2026-10-30', 'ITEM1', 'LAB1001', 2, 'INITIATED', 0, 38.52, 'Seller')
                    """);

            FinanceAnalyticsService analytics = new FinanceAnalyticsService(jdbc);
            // Window 2026-10-25..2026-11-10: Oct 25..31 (7d) return-covered, Nov 1..10 (10d) uncovered => mixed ACTUAL_PLUS_RATE!
            var mixed = analytics.customRange(
                    LocalDate.of(2026, 10, 25),
                    LocalDate.of(2026, 11, 10),
                    true,
                    false,
                    null,
                    new BigDecimal("7.0000"),
                    BigDecimal.ZERO
            );
            assertThat(mixed.meta().returnActualUsed()).isTrue();
            assertThat(mixed.meta().returnCoveredDays()).isEqualTo(7);
            assertThat(mixed.meta().returnCoveredThrough()).isEqualTo("2026-10-31");
            assertThat(mixed.meta().refundCostRecoveryRate()).isEqualByComparingTo("0");

            // LAB1001 sold 100 units on Oct 25 (all in return-covered month) at $18 => $1800 rev, $180 gross comm.
            // Actual Seller returns = 5 units => -$90.00 refund, +$9.00 comm credit => -$171.00 net comm.
            // Purchase = 100 * 30.0 = 3000.00 (0% recovery!); First-leg = 100 * (500/60) = 833.33 (finance priority!).
            var lab1001 = mixed.styles().stream().filter(s -> s.parentSku().equals("LAB1001")).findFirst().orElseThrow();
            assertThat(lab1001.refundBasis()).isEqualTo("ACTUAL_PLUS_RATE");
            assertThat(lab1001.refundQty()).isEqualTo(5);
            assertThat(lab1001.refundUsd()).isEqualByComparingTo("-90.00");
            assertThat(lab1001.commissionUsd()).isEqualByComparingTo("-171.00");
            assertThat(lab1001.costBasis()).isEqualTo("ASSUMPTION_FINANCE_FREIGHT");
            assertThat(lab1001.purchaseCostCny()).isEqualByComparingTo("3000.00");
            assertThat(lab1001.firstLegCostCny()).isCloseTo(new BigDecimal("833.33"), within(new BigDecimal("0.05")));

            // LAB1003 sold 20 units on Nov 10 (uncovered by Oct return file) => uses manual 15% refund rate (3 units, -$54)
            // and 0% recovery full supply cost: purchase = 20 * 25 = 500.00, first-leg = 20 * 5 = 100.00.
            var lab1003 = mixed.styles().stream().filter(s -> s.parentSku().equals("LAB1003")).findFirst().orElseThrow();
            assertThat(lab1003.costBasis()).isEqualTo("PROFIT_ASSUMPTION");
            assertThat(lab1003.refundQty()).isEqualTo(3);
            assertThat(lab1003.refundUsd()).isEqualByComparingTo("-54.00");
            assertThat(lab1003.purchaseCostCny()).isEqualByComparingTo("500.00");
            assertThat(lab1003.firstLegCostCny()).isEqualByComparingTo("100.00");

            // Daily reconciliation check across mixed actual + estimated days
            BigDecimal dailyRefundSum = mixed.dailyTrend().stream()
                    .map(FinanceAnalyticsService.DailyTrendPoint::refundUsd)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal dailyProfitSum = mixed.dailyTrend().stream()
                    .map(FinanceAnalyticsService.DailyTrendPoint::grossProfitCny)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(dailyRefundSum).isEqualByComparingTo("144.00");
            assertThat(dailyProfitSum).isCloseTo(mixed.kpi().grossProfitCny(), within(new BigDecimal("0.50")));

            // Fully return-covered window (Oct 25..31) uses pure ACTUAL_RETURN
            var octOnly = analytics.customRange(
                    LocalDate.of(2026, 10, 25),
                    LocalDate.of(2026, 10, 31),
                    true,
                    true,
                    100,
                    new BigDecimal("7.0000"),
                    BigDecimal.ZERO
            );
            assertThat(octOnly.meta().returnCoveredDays()).isEqualTo(7);
            assertThat(octOnly.meta().lowSampleFallbackSkuCount()).isZero();
            assertThat(octOnly.styles().getFirst().refundBasis()).isEqualTo("ACTUAL_RETURN");
            assertThat(octOnly.costBreakdown().stream().filter(b -> b.key().equals("refund")).findFirst().orElseThrow().sourceTag())
                    .isEqualTo("实退明细");
        } finally {
            ds.destroy();
        }
    }

    private SingleConnectionDataSource createEstimateFixture() throws Exception {
        Path file = tempDir.resolve("2026年10月份沃尔玛利润表新 -示例公司.xlsx");
        createSampleEra3Workbook(file);

        String jdbcUrl = "jdbc:h2:mem:fin_est_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        SingleConnectionDataSource ds = new SingleConnectionDataSource(jdbcUrl, "sa", "", true);
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            createFinanceWorkspaceTable(jdbc);
            String ddl = new ClassPathResource("db/migration/V90__finance_profit.sql")
                    .getContentAsString(StandardCharsets.UTF_8)
                    .replaceAll("(?m)^--.*$", "");
            for (String stmt : ddl.split(";")) {
                if (!stmt.trim().isEmpty()) jdbc.execute(stmt.trim());
            }
            // Minimal live tables used by Option-A estimator
            jdbc.execute("""
                    create table wm_ads_import_file (
                        id bigint primary key,
                        workspace_id bigint not null,
                        active boolean not null
                    )""");
            jdbc.execute("""
                    create table wm_ads_order_record_valid (
                        workspace_id bigint not null,
                        import_file_id bigint not null,
                        order_date date not null,
                        sku varchar(180) not null,
                        parent_sku varchar(80),
                        quantity decimal(18,4) not null,
                        item_cost decimal(18,4) not null
                    )""");
            jdbc.execute("""
                    create table wm_ads_dashboard_ad_daily (
                        workspace_id bigint not null,
                        report_date date not null,
                        ad_spend decimal(24,6) not null
                    )""");
            jdbc.execute("""
                    create table wm_ads_dashboard_ad_sku_daily (
                        workspace_id bigint not null,
                        report_date date not null,
                        parent_sku varchar(80) not null,
                        ad_spend decimal(24,6) not null
                    )""");
            jdbc.execute("""
                    create table wm_ads_profit_assumption (
                        workspace_id bigint not null,
                        parent_sku varchar(80) not null,
                        purchase_cost decimal(18,6),
                        first_leg decimal(18,6),
                        delivery_fee decimal(18,6),
                        refund_rate decimal(18,8),
                        prefer_manual_refund_rate boolean not null default false
                    )""");

            new FinanceImportService(jdbc, new FinanceWorkbookParser(), new DataSourceTransactionManager(ds))
                    .importDirectory(tempDir, 1L);

            // Seed 2026-11 (10.18..11.14 completed 28-day cycle) + 2026-12 MTD (11.15..11.19 in progress)
            // Known SKU LAB1001 + brand-new SKU LAB1003 (backed by profit_assumption)
            jdbc.update("""
                    insert into wm_ads_profit_assumption values
                        (1, 'LAB1003', 25.0, 5.0, 4.5, 0.15, true),
                        (1, 'LAB1001', null, null, null, 0.25, false)
                    """);
            jdbc.update("insert into wm_ads_import_file values (1, 1, true), (2, 1, false)");
            jdbc.update("""
                    insert into wm_ads_order_record_valid values
                        (1, 1, date '2026-10-25', 'LAB1001-M-WFS', 'LAB1001', 100, 18.00),
                        (1, 1, date '2026-11-10', 'LAB1003-XL-WFS', 'LAB1003', 20, 18.00),
                        (1, 1, date '2026-11-19', 'LAB1001-M-WFS', 'LAB1001', 30, 18.00),
                        (1, 2, date '2026-11-10', 'LAB1001-M-WFS', 'LAB1001', 5, 29.00),
                        (1, 2, date '2026-12-15', 'LAB1001-M-WFS', 'LAB1001', 1, 100.00)
                    """);
            jdbc.update("insert into wm_ads_dashboard_ad_daily values (1, date '2026-10-25', 80.00)");
            jdbc.update("insert into wm_ads_dashboard_ad_daily values (1, date '2026-11-18', 20.00)");
            jdbc.update("insert into wm_ads_dashboard_ad_sku_daily values (1, date '2026-10-25', 'LAB1001', 70.00)");
            jdbc.update("insert into wm_ads_dashboard_ad_sku_daily values (1, date '2026-11-18', 'LAB1001', 20.00)");
            return ds;
        } catch (Exception e) {
            ds.destroy();
            throw e;
        }
    }

    private void createFinanceWorkspaceTable(JdbcTemplate jdbc) {
        jdbc.execute("""
                create table wm_ads_workspace (
                    id bigint primary key,
                    store_abbreviation varchar(12),
                    sku_prefixes varchar(1000)
                )
                """);
        jdbc.update("insert into wm_ads_workspace values (1, 'LAB', 'lab')");
    }

    private void createSampleEra3Workbook(Path target) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            // Store P&L sheet
            XSSFSheet store = wb.createSheet("利润表（店铺)");
            store.createRow(0).createCell(0).setCellValue("示例乙公司Walmart2026年利润表");
            XSSFRow hdr = store.createRow(1);
            String[] headers = {"账号", "项目", "费用占比", "汇总", "9月占比", "9月（8.23-9.19）", "10月占比", "10月（9.20-10.17）"};
            for (int i = 0; i < headers.length; i++) hdr.createCell(i).setCellValue(headers[i]);

            Object[][] storeData = {
                    {"LAB-US", "销售收入", 0.0, 1800.0, 0.0, 800.0, 0.0, 1000.0},
                    {"", "销售订单退款", 0.1, -180.0, 0.1, -80.0, 0.1, -100.0},
                    {"", "平台佣金", 0.06, -108.0, 0.06, -48.0, 0.06, -60.0},
                    {"", "WFS配送", 0.30, -540.0, 0.30, -240.0, 0.30, -300.0},
                    {"", "广告费", 0.04, -72.0, 0.04, -32.0, 0.04, -40.0},
                    {"", "仓储费", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                    {"", "库存赔偿费", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                    {"", "库存处理费", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                    {"", "平台其他费用", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                    {"", "当月结算款", 0.50, 900.0, 0.50, 400.0, 0.50, 500.0},
                    {"", "当月结算比例", 0.0, 0.50, 0.0, 0.50, 0.0, 0.50},
                    {"", "汇率", 0.0, 6.7351, 0.0, 6.7809, 0.0, 6.7351},
                    {"", "结算金额（CNY）", 0.0, 6079.91, 0.0, 2712.36, 0.0, 3367.55},
                    {"", "总销量件数", 0.0, 110, 0.0, 50, 0.0, 60},
                    {"", "退款订单数", 0.0, 11, 0.0, 5, 0.0, 6},
                    {"", "退货件数", 0.0, -4, 0.0, -2, 0.0, -2},
                    {"", "采购成本", 0.0, -3480.0, 0.0, -1500.0, 0.0, -1980.0},
                    {"", "头程运费", 0.0, -895.0, 0.0, -400.0, 0.0, -495.0},
                    {"", "自配送运费", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                    {"", "站外广告费", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0},
                    {"", "站外费", 0.0, -100.0, 0.0, 0.0, 0.0, -100.0},
                    {"", "毛利", 0.0, 1604.91, 0.0, 812.36, 0.0, 792.55},
                    {"", "利润率", 0.0, 0.13, 0.0, 0.1497, 0.0, 0.1177},
                    // Other account that must be ignored
                    {"OTHER-US", "销售收入", 0.0, 99999.0, 0.0, 50000.0, 0.0, 49999.0},
                    {"", "毛利", 0.0, 12345.0, 0.0, 6000.0, 0.0, 6345.0}
            };
            for (int r = 0; r < storeData.length; r++) {
                XSSFRow row = store.createRow(r + 2);
                for (int c = 0; c < storeData[r].length; c++) {
                    Object val = storeData[r][c];
                    if (val instanceof String s) row.createCell(c).setCellValue(s);
                    else if (val instanceof Number n) row.createCell(c).setCellValue(n.doubleValue());
                }
            }

            // Style P&L sheet (only 2026-10)
            XSSFSheet style = wb.createSheet("利润表（单款）");
            String[] sh = {
                    "公司", "站点", "SKU", "国家", "Listing状态", "季节", "类目", "负责人", "汇率", "客单价",
                    "销量", "销售额", "退款量", "退款", "退款率", "WFS发货费", "平台费（佣金）", "促销折扣",
                    "广告费", "仓储费", "库存赔偿费", "库存处理费", "其他平台费用", "销售净额", "销售净额(CNY)",
                    "产品成本", "头程成本", "站外费", "利润", "利润率", "退货数量"
            };
            XSSFRow shRow = style.createRow(0);
            for (int i = 0; i < sh.length; i++) shRow.createCell(i).setCellValue(sh[i]);

            List<Object[]> styleRows = List.of(
                    new Object[]{"示例公司", "LAB-US", "LAB1001", "US", "现售", "春夏", "睡衣套装", "示例人员", 6.7351, 16.67,
                            60, 1000.0, 6, -100.0, 0.1, -300.0, -60.0, 0.0,
                            -40.0, 0.0, 0.0, 0.0, 0.0, 500.0, 3367.55,
                            2000.0, 500.0, -100.0, 767.55, 0.1140, -2},
                    new Object[]{"示例公司", "LAB-US", "LAB1002", "US", "清算", "春夏", "女士上衣", "示例人员", 6.7351, 0.0,
                            0, 0.0, 0, 0.0, 0.0, 0.0, 0.0, 0.0,
                            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                            -20.0, -5.0, 0.0, 25.0, 0.0, -1},
                    new Object[]{"示例乙公司", "OTHER-US", "OTHER2001", "US", "现售", "四季", "男士长裤", "示例乙人员", 6.7351, 19.99,
                            500, 9995.0, 10, -200.0, 0.02, -2000.0, -600.0, 0.0,
                            -500.0, -50.0, 0.0, 0.0, 0.0, 6645.0, 44754.74,
                            15000.0, 4000.0, 0.0, 25754.74, 0.38, -5}
            );
            for (int r = 0; r < styleRows.size(); r++) {
                XSSFRow row = style.createRow(r + 1);
                Object[] data = styleRows.get(r);
                for (int c = 0; c < data.length; c++) {
                    Object val = data[c];
                    if (val instanceof String s) row.createCell(c).setCellValue(s);
                    else if (val instanceof Number n) row.createCell(c).setCellValue(n.doubleValue());
                }
            }

            try (var out = Files.newOutputStream(target)) {
                wb.write(out);
            }
        }
    }
}
