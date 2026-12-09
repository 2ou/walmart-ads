package com.ai.walmartads.finance;

import com.ai.walmartads.product.application.RefundRateService;
import com.ai.walmartads.returns.application.ReturnQuerySupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Option-A real-time estimation engine for un-finalized Walmart finance cycles.
 *
 * <p>Combines live workspace data (LingXing orders &amp; ad spend, plus WFS settlement/storage if already
 * uploaded for the period) with recency-weighted per-style historical finance calibration rates
 * and current catalog or manually maintained assumptions.</p>
 */
@Service
public class FinanceEstimateService {

    public static final String STAGE_ACTUAL = "ACTUAL";
    public static final String STAGE_COMPLETED = "COMPLETED_ESTIMATE";
    public static final String STAGE_IN_PROGRESS = "IN_PROGRESS_ESTIMATE";
    public static final String STAGE_CUSTOM_RANGE = "CUSTOM_RANGE";
    public static final int DEFAULT_MIN_REFUND_SOLD_SAMPLE = 100;
    public static final int MAX_CUSTOM_RANGE_DAYS = 366;

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final BigDecimal DEFAULT_FX = new BigDecimal("6.8000");
    static final BigDecimal REFUND_COST_RECOVERY_RATE = ZERO;
    private static final BigDecimal PRETAX_REFUND_DIVISOR = new BigDecimal("1.07");
    private static final BigDecimal NEW_SKU_RETURN_WFS_FACTOR = new BigDecimal("0.45");
    private static final BigDecimal MIN_HISTORICAL_REVENUE = new BigDecimal("250");
    private static final BigDecimal LOW_PRICE_COMMISSION = new BigDecimal("0.05");
    private static final BigDecimal MID_PRICE_COMMISSION = new BigDecimal("0.10");
    private static final BigDecimal HIGH_PRICE_COMMISSION = new BigDecimal("0.15");
    private static final BigDecimal LOW_PRICE_THRESHOLD = new BigDecimal("15");
    private static final BigDecimal MID_PRICE_THRESHOLD = new BigDecimal("20");
    private static final String UNASSIGNED_STYLE = "未归属";
    private static final int CYCLE_DAYS = 28;
    private static final Pattern PERIOD_END_MD = Pattern.compile("(\\d{1,2})\\.(\\d{1,2})\\s*$");

    private final JdbcTemplate jdbc;
    private final RefundRateService refundRateService;
    private final FinanceCommissionRuleService commissionRules;

    public FinanceEstimateService(JdbcTemplate jdbc) {
        this(jdbc, new RefundRateService(new NamedParameterJdbcTemplate(jdbc)),
                new FinanceCommissionRuleService(jdbc));
    }

    @Autowired
    public FinanceEstimateService(JdbcTemplate jdbc, RefundRateService refundRateService,
                                  FinanceCommissionRuleService commissionRules) {
        this.jdbc = jdbc;
        this.refundRateService = refundRateService;
        this.commissionRules = commissionRules;
    }

    public record EstimateOptions(
            String targetEstimateMonth,
            LocalDate customStartDate,
            LocalDate customEndDate,
            BigDecimal overrideExchangeRate,
            BigDecimal overrideOffsiteFeeCny
    ) {
        public static EstimateOptions defaults() {
            return new EstimateOptions(null, null, null, null, null);
        }
    }

    public record CustomRangeOptions(
            LocalDate startDate,
            LocalDate endDate,
            BigDecimal overrideExchangeRate,
            BigDecimal overrideOffsiteFeeCny,
            boolean onlySettledAdDays,
            boolean preferManualOnLowSample,
            int minRefundSoldSample
    ) {
        public static CustomRangeOptions defaults() {
            return new CustomRangeOptions(null, null, null, null, true, true, DEFAULT_MIN_REFUND_SOLD_SAMPLE);
        }
    }

    public record DailyPoint(
            LocalDate date,
            int salesQty,
            BigDecimal salesRevenueUsd,
            BigDecimal salesRevenueCny,
            BigDecimal refundUsd,
            BigDecimal commissionUsd,
            BigDecimal wfsFeeUsd,
            BigDecimal adSpendUsd,
            BigDecimal storageFeeUsd,
            BigDecimal netSettlementUsd,
            BigDecimal netSettlementCny,
            BigDecimal purchaseCostCny,
            BigDecimal firstLegCostCny,
            BigDecimal offsiteFeeCny,
            BigDecimal grossProfitCny,
            BigDecimal profitMargin,
            boolean adCovered,
            boolean wfsActual,
            boolean storageActual,
            boolean returnActual
    ) {
    }

    public record CustomRangeResult(
            LocalDate requestedStartDate,
            LocalDate requestedEndDate,
            LocalDate effectiveStartDate,
            LocalDate effectiveEndDate,
            int requestedDays,
            int effectiveDays,
            int excludedUnsettledAdDays,
            boolean onlySettledAdDays,
            boolean preferManualOnLowSample,
            int minRefundSoldSample,
            int lowSampleFallbackSkuCount,
            LocalDate earliestOrderDate,
            LocalDate latestOrderDate,
            LocalDate latestAdDate,
            LocalDate wfsCoveredThrough,
            LocalDate storageCoveredThrough,
            LocalDate returnCoveredThrough,
            List<String> calibrationMonths,
            BigDecimal defaultExchangeRate,
            BigDecimal exchangeRate,
            BigDecimal offsiteFeeCny,
            boolean wfsActualUsed,
            boolean storageActualUsed,
            boolean returnActualUsed,
            int adCoveredDays,
            int wfsCoveredDays,
            int storageCoveredDays,
            int returnCoveredDays,
            EstimatedStore store,
            List<EstimatedStyle> styles,
            List<DailyPoint> dailyPoints,
            String emptyReason
    ) {
    }

    public record EstimatedCycle(
            String reportMonth,
            String settlementPeriod,
            LocalDate periodStart,
            LocalDate periodEnd,
            LocalDate plannedEnd,
            int elapsedDays,
            int plannedDays,
            String estimateStage,
            LocalDate latestOrderDate,
            LocalDate latestAdDate,
            List<String> calibrationMonths,
            BigDecimal defaultExchangeRate,
            BigDecimal exchangeRate,
            BigDecimal offsiteFeeCny,
            boolean wfsActualUsed,
            boolean storageActualUsed,
            boolean returnActualUsed,
            int adCoveredDays,
            int wfsCoveredDays,
            int storageCoveredDays,
            int returnCoveredDays,
            LocalDate wfsCoveredThrough,
            LocalDate storageCoveredThrough,
            LocalDate returnCoveredThrough,
            EstimatedStore store,
            List<EstimatedStyle> styles
    ) {
    }

    public record EstimatedStore(
            String accountCode,
            String companyName,
            int reportYear,
            String reportMonth,
            String settlementPeriod,
            BigDecimal exchangeRate,
            BigDecimal salesRevenueUsd,
            BigDecimal refundUsd,
            BigDecimal commissionUsd,
            BigDecimal wfsFeeUsd,
            BigDecimal adSpendUsd,
            BigDecimal storageFeeUsd,
            BigDecimal inventoryReimbursementUsd,
            BigDecimal inventoryDisposalUsd,
            BigDecimal promoDiscountUsd,
            BigDecimal otherPlatformFeeUsd,
            BigDecimal netSettlementUsd,
            BigDecimal settlementRatio,
            BigDecimal netSettlementCny,
            BigDecimal purchaseCostCny,
            BigDecimal firstLegFreightCny,
            BigDecimal offsiteFeeCny,
            BigDecimal grossProfitCny,
            BigDecimal profitMargin,
            int salesQty,
            int refundQty,
            int returnQty
    ) {
    }

    public record EstimatedStyle(
            String reportMonth,
            String parentSku,
            BigDecimal exchangeRate,
            BigDecimal avgSellingPriceUsd,
            int salesQty,
            BigDecimal salesRevenueUsd,
            int refundQty,
            BigDecimal refundUsd,
            int returnQty,
            BigDecimal wfsFeeUsd,
            BigDecimal commissionUsd,
            BigDecimal promoDiscountUsd,
            BigDecimal adSpendUsd,
            BigDecimal storageFeeUsd,
            BigDecimal inventoryReimbursementUsd,
            BigDecimal inventoryDisposalUsd,
            BigDecimal otherPlatformFeeUsd,
            BigDecimal netSettlementUsd,
            BigDecimal netSettlementCny,
            BigDecimal purchaseCostCny,
            BigDecimal firstLegCostCny,
            BigDecimal offsiteFeeCny,
            BigDecimal profitCny,
            String costBasis,
            String refundBasis,
            String commissionBasis
    ) {
    }

    public List<EstimatedCycle> estimatePendingCycles(
            String latestFinalMonth,
            String latestFinalSettlementPeriod,
            BigDecimal latestFinalExchangeRate,
            String accountCode,
            String companyName,
            EstimateOptions options
    ) {
        if (latestFinalMonth == null || latestFinalMonth.isBlank()) {
            return List.of();
        }
        LocalDate latestOrderDate = queryMaxDate("""
                select max(o.order_date)
                  from wm_ads_order_record_valid o
                  join wm_ads_import_file f on f.id = o.import_file_id and f.active = true
                """);
        if (latestOrderDate == null) {
            return List.of();
        }
        LocalDate lastFinalEnd = resolveFinalPeriodEnd(latestFinalMonth, latestFinalSettlementPeriod);
        if (!latestOrderDate.isAfter(lastFinalEnd)) {
            return List.of();
        }
        LocalDate returnCoveredThrough = queryReturnCoveredThrough();
        SourceCutoffs sourceCutoffs = new SourceCutoffs(latestOrderDate,
                queryMaxDate("select max(report_date) from wm_ads_dashboard_ad_daily"),
                queryMaxDate("select max(period_end) from wm_ads_wfs_fulfillment_fee where txn_date is not null"),
                queryMaxDate("select max(period_end) from wm_ads_wfs_storage_fee"),
                returnCoveredThrough);

        LocalDate firstPendingDay = lastFinalEnd.plusDays(1);
        DateRange custom = customRange(options, firstPendingDay, latestOrderDate);
        Calibration calibration = buildCalibration(latestFinalExchangeRate);
        YearMonth baseYm = YearMonth.parse(latestFinalMonth);
        LocalDate cursorStart = firstPendingDay;
        List<EstimatedCycle> cycles = new ArrayList<>();
        int step = 1;

        while (!cursorStart.isAfter(latestOrderDate) && step <= 6) {
            String monthCode = baseYm.plusMonths(step).toString();
            LocalDate plannedEnd = cursorStart.plusDays(CYCLE_DAYS - 1L);
            boolean targetMonth = options != null && monthCode.equals(options.targetEstimateMonth());
            boolean isTargetOverride = custom != null && targetMonth;
            LocalDate effectiveStart = cursorStart;
            LocalDate effectiveEnd = earlier(latestOrderDate, plannedEnd);
            cursorStart = plannedEnd.plusDays(1);
            step++;

            if (isTargetOverride) {
                effectiveStart = custom.start();
                effectiveEnd = custom.end();
            } else if (custom != null && monthCode.compareTo(options.targetEstimateMonth()) < 0) {
                effectiveEnd = earlier(effectiveEnd, custom.start().minusDays(1));
            } else if (custom != null) {
                effectiveStart = later(effectiveStart, custom.end().plusDays(1));
            }
            if (effectiveStart.isAfter(effectiveEnd)) continue;

            boolean inProgress = !isTargetOverride && latestOrderDate.isBefore(plannedEnd);
            String stage = inProgress ? STAGE_IN_PROGRESS : STAGE_COMPLETED;
            int elapsedDays = (int) ChronoUnit.DAYS.between(effectiveStart, effectiveEnd) + 1;
            LocalDate effectivePlannedEnd = custom == null || inProgress ? plannedEnd : effectiveEnd;
            int plannedDays = Math.toIntExact(ChronoUnit.DAYS.between(effectiveStart, effectivePlannedEnd) + 1);

            boolean appliesOverride = options != null && (options.targetEstimateMonth() == null || targetMonth);
            BigDecimal fx = (appliesOverride && options.overrideExchangeRate() != null
                    && options.overrideExchangeRate().compareTo(ZERO) > 0)
                    ? options.overrideExchangeRate()
                    : calibration.defaultExchangeRate();
            BigDecimal offsiteCny = (appliesOverride && options.overrideOffsiteFeeCny() != null)
                    ? options.overrideOffsiteFeeCny()
                    : ZERO;

            EstimatedCycle cycle = computeCycle(
                    monthCode,
                    accountCode,
                    companyName,
                    effectiveStart,
                    effectiveEnd,
                    effectivePlannedEnd,
                    elapsedDays,
                    plannedDays,
                    stage,
                    sourceCutoffs,
                    calibration,
                    fx,
                    offsiteCny
            );
            if (cycle != null) {
                cycles.add(cycle);
            }
        }
        return cycles;
    }

    /**
     * Computes real-time store, style, and daily profit for any arbitrary date window,
     * independent of fixed Walmart settlement cycles.
     */
    public CustomRangeResult computeCustomRange(
            BigDecimal latestFinalExchangeRate,
            String accountCode,
            String companyName,
            CustomRangeOptions rawOptions
    ) {
        CustomRangeOptions options = rawOptions == null ? CustomRangeOptions.defaults() : rawOptions;
        boolean onlySettledAdDays = options.onlySettledAdDays();
        boolean preferManualOnLowSample = options.preferManualOnLowSample();
        int minSoldSample = Math.max(0, Math.min(10000, options.minRefundSoldSample()));

        LocalDate earliestOrderDate = queryMaxDate("""
                select min(o.order_date)
                  from wm_ads_order_record_valid o
                  join wm_ads_import_file f on f.id = o.import_file_id and f.active = true
                """);
        LocalDate latestOrderDate = queryMaxDate("""
                select max(o.order_date)
                  from wm_ads_order_record_valid o
                  join wm_ads_import_file f on f.id = o.import_file_id and f.active = true
                """);
        LocalDate latestAdDate = queryMaxDate("select max(report_date) from wm_ads_dashboard_ad_daily");
        LocalDate wfsThrough = queryMaxDate("select max(period_end) from wm_ads_wfs_fulfillment_fee where txn_date is not null");
        LocalDate storageThrough = queryMaxDate("select max(period_end) from wm_ads_wfs_storage_fee");
        LocalDate returnThrough = queryReturnCoveredThrough();

        Calibration cal = buildCalibration(latestFinalExchangeRate);
        BigDecimal fx = (options.overrideExchangeRate() != null && options.overrideExchangeRate().compareTo(ZERO) > 0)
                ? options.overrideExchangeRate()
                : cal.defaultExchangeRate();
        BigDecimal offsiteTotalCny = options.overrideOffsiteFeeCny() != null ? options.overrideOffsiteFeeCny() : ZERO;

        LocalDate anchorEnd;
        if (onlySettledAdDays && latestAdDate != null) {
            anchorEnd = latestOrderDate != null ? earlier(latestOrderDate, latestAdDate) : latestAdDate;
        } else {
            anchorEnd = latestOrderDate != null ? latestOrderDate : latestAdDate;
        }

        LocalDate reqStart = options.startDate();
        LocalDate reqEnd = options.endDate();
        if (reqStart == null && reqEnd == null) {
            if (anchorEnd == null) {
                return emptyCustomResult(null, null, 0, 0, onlySettledAdDays, preferManualOnLowSample, minSoldSample,
                        earliestOrderDate, latestOrderDate, latestAdDate, wfsThrough, storageThrough, returnThrough,
                        cal, fx, offsiteTotalCny, "当前工作区尚未同步订单或广告数据");
            }
            reqEnd = anchorEnd;
            reqStart = anchorEnd.minusDays(29);
        } else if (reqStart == null) {
            reqStart = reqEnd.minusDays(29);
        } else if (reqEnd == null) {
            reqEnd = anchorEnd != null ? later(reqStart, anchorEnd) : reqStart;
        }

        if (reqStart.isAfter(reqEnd)) {
            throw new IllegalArgumentException("结束日期不能早于开始日期");
        }
        int requestedDays = Math.toIntExact(ChronoUnit.DAYS.between(reqStart, reqEnd) + 1);
        if (requestedDays > MAX_CUSTOM_RANGE_DAYS) {
            throw new IllegalArgumentException("自定义时间跨度最多支持 " + MAX_CUSTOM_RANGE_DAYS + " 天");
        }

        LocalDate effStart = reqStart;
        LocalDate effEnd = reqEnd;
        int excludedUnsettledAdDays = 0;
        if (onlySettledAdDays) {
            if (latestAdDate == null) {
                return emptyCustomResult(reqStart, reqEnd, requestedDays, requestedDays,
                        true, preferManualOnLowSample, minSoldSample,
                        earliestOrderDate, latestOrderDate, null, wfsThrough, storageThrough, returnThrough,
                        cal, fx, offsiteTotalCny, "当前工作区尚未同步广告结算数据，可关闭「仅算已结算广告日」按订单查看");
            }
            if (reqStart.isAfter(latestAdDate)) {
                return emptyCustomResult(reqStart, reqEnd, requestedDays, requestedDays,
                        true, preferManualOnLowSample, minSoldSample,
                        earliestOrderDate, latestOrderDate, latestAdDate, wfsThrough, storageThrough, returnThrough,
                        cal, fx, offsiteTotalCny,
                        "所选日期均晚于最近广告结算日（" + latestAdDate + "），可关闭「仅算已结算广告日」查看未含广告的订单预估");
            }
            if (reqEnd.isAfter(latestAdDate)) {
                effEnd = latestAdDate;
                excludedUnsettledAdDays = Math.toIntExact(ChronoUnit.DAYS.between(effEnd, reqEnd));
            }
        }

        int effectiveDays = Math.toIntExact(ChronoUnit.DAYS.between(effStart, effEnd) + 1);

        WfsActuals wfsActual = loadWfsActuals(effStart, effEnd);
        StorageActuals storageActual = loadStorageActuals(effStart, effEnd);
        ReturnActuals returnActual = loadReturnActuals(effStart, effEnd);
        LiveOrderData orderData = loadLiveOrdersWithDaily(effStart, effEnd,
                wfsActual.coverage(), storageActual.coverage(), returnActual.coverage(),
                cal.commissionRules(), cal.itemsBySku());
        LiveAdData adData = loadLiveAdsWithDaily(effStart, effEnd);

        Map<String, OrderAgg> ordersBySku = orderData.bySku();
        Map<String, BigDecimal> adsBySku = adData.bySku();
        BigDecimal totalLiveAds = adData.total();
        int adCoveredDays = adData.coveredDays();

        if (ordersBySku.isEmpty() && adsBySku.isEmpty() && isZero(totalLiveAds) && isZero(offsiteTotalCny)
                && wfsActual.bySku().isEmpty() && storageActual.bySku().isEmpty() && returnActual.bySku().isEmpty()) {
            return emptyCustomResult(reqStart, reqEnd, requestedDays, excludedUnsettledAdDays,
                    onlySettledAdDays, preferManualOnLowSample, minSoldSample,
                    earliestOrderDate, latestOrderDate, latestAdDate, wfsThrough, storageThrough, returnThrough,
                    cal, fx, offsiteTotalCny, "所选区间内暂无订单、广告或 WFS 费用记录");
        }

        Set<String> allSkus = new LinkedHashSet<>(ordersBySku.keySet());
        allSkus.addAll(adsBySku.keySet());
        allSkus.addAll(wfsActual.bySku().keySet());
        allSkus.addAll(storageActual.bySku().keySet());
        allSkus.addAll(returnActual.bySku().keySet());

        BigDecimal totalRevUsd = ordersBySku.values().stream()
                .map(OrderAgg::revUsd)
                .reduce(ZERO, BigDecimal::add);
        BigDecimal sumAttributedAds = adsBySku.values().stream().reduce(ZERO, BigDecimal::add);
        BigDecimal unattributedAds = adCoveredDays > 0 ? totalLiveAds.subtract(sumAttributedAds) : ZERO;
        if (isZero(totalRevUsd) && (!isZero(unattributedAds) || !isZero(offsiteTotalCny))) {
            allSkus.add(UNASSIGNED_STYLE);
        }

        String monthTag = YearMonth.from(effEnd).toString();
        Map<String, SkuRateModel> rateModels = new HashMap<>(allSkus.size());
        List<EstimatedStyle> styleRows = new ArrayList<>(allSkus.size());
        int lowSampleFallbackSkuCount = 0;
        int returnCoveredDays = returnActual.coverage().days();
        boolean allDaysReturnCovered = returnCoveredDays == effectiveDays;

        BigDecimal sRevUsd = ZERO, sRefundUsd = ZERO, sCommUsd = ZERO, sWfsUsd = ZERO;
        BigDecimal sAdUsd = ZERO, sStorageUsd = ZERO, sReimbUsd = ZERO, sDispUsd = ZERO, sOtherUsd = ZERO;
        BigDecimal sNetUsd = ZERO, sNetCny = ZERO, sPurCny = ZERO, sFlCny = ZERO, sOffCny = ZERO, sProfCny = ZERO;
        int sQty = 0, sRefQty = 0, sRetQty = 0;

        for (String sku : allSkus) {
            OrderAgg o = ordersBySku.getOrDefault(sku, OrderAgg.EMPTY);
            int qty = o.qty().setScale(0, RoundingMode.HALF_UP).intValue();
            BigDecimal revUsd = o.revUsd();
            BigDecimal revShare = !isZero(totalRevUsd) ? revUsd.divide(totalRevUsd, 8, RoundingMode.HALF_UP) : ZERO;
            BigDecimal aspUsd = safeDiv(revUsd, o.qty());

            SkuCalibration sc = cal.bySku().get(sku);
            AssumptionCost pa = cal.assumptions().get(sku);
            BigDecimal prodDeliveryFee = cal.productDeliveryFees().get(sku);

            RefundRates refundRates = refundRates(sku, sc, pa, cal, preferManualOnLowSample, minSoldSample);
            BigDecimal refAmtRate = refundRates.amount();
            BigDecimal unitRefRate = refundRates.units();

            ReturnSkuAgg retAgg = returnActual.bySku().getOrDefault(sku, ReturnSkuAgg.EMPTY);
            BigDecimal returnUnitPrice = resolveReturnUnitPrice(aspUsd, sc, retAgg);
            BigDecimal actualRefundUsd = retAgg.preTaxUsd(returnUnitPrice);
            BigDecimal actualRefundQty = retAgg.qty();
            BigDecimal estRefundUsd = o.revWithoutReturns().multiply(refAmtRate);
            BigDecimal estRefundQty = o.qtyWithoutReturns().multiply(unitRefRate);
            BigDecimal totalRefundPosUsd = actualRefundUsd.add(estRefundUsd);
            BigDecimal refundUsd = totalRefundPosUsd.negate();
            int refundQty = actualRefundQty.add(estRefundQty).setScale(0, RoundingMode.HALF_UP).intValue();
            int returnQty = returnCoveredDays > 0
                    ? actualRefundQty.add(o.qtyWithoutReturns().multiply(cal.storeReturnRate())).setScale(0, RoundingMode.HALF_UP).intValue()
                    : BigDecimal.valueOf(qty).multiply(cal.storeReturnRate()).setScale(0, RoundingMode.HALF_UP).intValue();

            BigDecimal effectiveCommRate = !isZero(revUsd)
                    ? safeDiv(o.grossCommission(), revUsd)
                    : standardCommissionRate(returnUnitPrice);
            BigDecimal actualRefundedComm = actualRefundUsd.multiply(effectiveCommRate);
            BigDecimal estRefundedComm = o.grossCommWithoutReturns().multiply(refAmtRate);
            BigDecimal commUsd = o.grossCommission().subtract(actualRefundedComm).subtract(estRefundedComm).negate();

            String skuRefundBasis;
            if (allDaysReturnCovered) {
                skuRefundBasis = "ACTUAL_RETURN";
            } else if (returnCoveredDays > 0) {
                skuRefundBasis = "ACTUAL_PLUS_RATE";
                if (o.revWithoutReturns().signum() > 0 && "MANUAL_LOW_SAMPLE".equals(refundRates.basis())) {
                    lowSampleFallbackSkuCount++;
                }
            } else {
                skuRefundBasis = refundRates.basis();
                if ("MANUAL_LOW_SAMPLE".equals(refundRates.basis())) {
                    lowSampleFallbackSkuCount++;
                }
            }

            WfsSkuFee wf = wfsActual.bySku().getOrDefault(sku, WfsSkuFee.ZERO_FEE);
            BigDecimal wfsUnit = estimatedWfsUnit(prodDeliveryFee, pa, sc, unitRefRate, cal.storeWfsUnitFeeUsd());
            BigDecimal wfsUsd = wf.wfsFeeUsd().subtract(o.qtyWithoutWfs().multiply(wfsUnit));
            BigDecimal reimbUsd = wf.reimbUsd();
            BigDecimal dispUsd = wf.disposalUsd();
            BigDecimal otherUsd = wf.otherUsd();

            BigDecimal skuAd = adsBySku.getOrDefault(sku, ZERO).add(
                    isZero(totalRevUsd) && UNASSIGNED_STYLE.equals(sku) ? unattributedAds : unattributedAds.multiply(revShare));
            BigDecimal adUsd = skuAd.negate();

            BigDecimal storageUsd = storageActual.bySku().getOrDefault(sku, ZERO)
                    .add(o.revWithoutStorage().multiply(cal.storeStorageRate())).negate();

            BigDecimal netUsd = revUsd.add(refundUsd).add(commUsd).add(wfsUsd).add(adUsd)
                    .add(storageUsd).add(reimbUsd).add(dispUsd).add(otherUsd);
            BigDecimal netCny = netUsd.multiply(fx);

            SkuCostResult costResult = computeSupplyCost(o.qty(), revUsd, unitRefRate, pa, sc, cal, fx);
            BigDecimal purCny = costResult.purchaseCny();
            BigDecimal flCny = costResult.firstLegCny();
            rateModels.put(sku, new SkuRateModel(refAmtRate, unitRefRate, wfsUnit, pa, sc, returnUnitPrice, effectiveCommRate));

            BigDecimal skuOffsiteCny = isZero(totalRevUsd) && UNASSIGNED_STYLE.equals(sku)
                    ? offsiteTotalCny : offsiteTotalCny.multiply(revShare);
            BigDecimal profitCny = netCny.subtract(purCny).subtract(flCny).subtract(skuOffsiteCny);

            styleRows.add(new EstimatedStyle(
                    monthTag,
                    sku,
                    scale4(fx),
                    scale2(aspUsd),
                    qty,
                    scale2(revUsd),
                    refundQty,
                    scale2(refundUsd),
                    returnQty,
                    scale2(wfsUsd),
                    scale2(commUsd),
                    ZERO,
                    scale2(adUsd),
                    scale2(storageUsd),
                    scale2(reimbUsd),
                    scale2(dispUsd),
                    scale2(otherUsd),
                    scale2(netUsd),
                    scale2(netCny),
                    scale2(purCny),
                    scale2(flCny),
                    scale2(skuOffsiteCny),
                    scale2(profitCny),
                    costResult.costBasis(),
                    skuRefundBasis,
                    o.commissionBasis()
            ));

            sQty += qty;
            sRefQty += refundQty;
            sRetQty += returnQty;
            sRevUsd = sRevUsd.add(revUsd);
            sRefundUsd = sRefundUsd.add(refundUsd);
            sCommUsd = sCommUsd.add(commUsd);
            sWfsUsd = sWfsUsd.add(wfsUsd);
            sAdUsd = sAdUsd.add(adUsd);
            sStorageUsd = sStorageUsd.add(storageUsd);
            sReimbUsd = sReimbUsd.add(reimbUsd);
            sDispUsd = sDispUsd.add(dispUsd);
            sOtherUsd = sOtherUsd.add(otherUsd);
            sNetUsd = sNetUsd.add(netUsd);
            sNetCny = sNetCny.add(netCny);
            sPurCny = sPurCny.add(purCny);
            sFlCny = sFlCny.add(flCny);
            sOffCny = sOffCny.add(skuOffsiteCny);
            sProfCny = sProfCny.add(profitCny);
        }

        // Build per-day breakdown across [effStart, effEnd] using the exact same per-SKU rate & actual-return models
        List<DailyPoint> dailyPoints = new ArrayList<>(effectiveDays);
        for (LocalDate day = effStart; !day.isAfter(effEnd); day = day.plusDays(1)) {
            Map<String, OrderAgg> dayOrders = orderData.byDayAndSku().getOrDefault(day, Map.of());
            boolean dayReturnCovered = returnActual.coverage().covers(day);
            int dQty = 0;
            BigDecimal dRevUsd = ZERO, dRefundUsd = ZERO, dCommUsd = ZERO, dEstWfsUsd = ZERO;
            BigDecimal dEstStorageUsd = ZERO, dPurCny = ZERO, dFlCny = ZERO;

            for (Map.Entry<String, OrderAgg> e : dayOrders.entrySet()) {
                String sku = e.getKey();
                OrderAgg o = e.getValue();
                SkuRateModel rm = rateModels.get(sku);
                if (rm == null) continue;
                dQty += o.qty().setScale(0, RoundingMode.HALF_UP).intValue();
                dRevUsd = dRevUsd.add(o.revUsd());
                if (dayReturnCovered) {
                    dCommUsd = dCommUsd.add(o.grossCommission().negate());
                } else {
                    dRefundUsd = dRefundUsd.add(o.revUsd().multiply(rm.refAmtRate()).negate());
                    dCommUsd = dCommUsd.add(o.grossCommission().multiply(ONE.subtract(rm.refAmtRate())).negate());
                }
                dEstWfsUsd = dEstWfsUsd.subtract(o.qtyWithoutWfs().multiply(rm.wfsUnit()));
                dEstStorageUsd = dEstStorageUsd.subtract(o.revWithoutStorage().multiply(cal.storeStorageRate()));
                SkuCostResult dc = computeSupplyCost(o.qty(), o.revUsd(), rm.unitRefRate(), rm.pa(), rm.sc(), cal, fx);
                dPurCny = dPurCny.add(dc.purchaseCny());
                dFlCny = dFlCny.add(dc.firstLegCny());
            }

            if (dayReturnCovered) {
                Map<String, ReturnSkuAgg> dayReturns = returnActual.byDayAndSku().getOrDefault(day, Map.of());
                for (Map.Entry<String, ReturnSkuAgg> re : dayReturns.entrySet()) {
                    SkuRateModel rm = rateModels.get(re.getKey());
                    BigDecimal unitPrice = rm != null ? rm.returnUnitPrice() : resolveReturnUnitPrice(ZERO, null, re.getValue());
                    BigDecimal commRate = rm != null ? rm.effectiveCommRate() : standardCommissionRate(unitPrice);
                    BigDecimal actualUsd = re.getValue().preTaxUsd(unitPrice);
                    dRefundUsd = dRefundUsd.subtract(actualUsd);
                    dCommUsd = dCommUsd.add(actualUsd.multiply(commRate));
                }
            }

            WfsSkuFee dayWf = wfsActual.byDay().getOrDefault(day, WfsSkuFee.ZERO_FEE);
            BigDecimal dWfsUsd = dayWf.wfsFeeUsd().add(dEstWfsUsd);
            BigDecimal dReimbUsd = dayWf.reimbUsd();
            BigDecimal dDispUsd = dayWf.disposalUsd();
            BigDecimal dOtherUsd = dayWf.otherUsd();

            boolean dayAdCovered = adData.totalByDay().containsKey(day);
            BigDecimal dayAdRaw = adCoveredDays > 0
                    ? (dayAdCovered ? adData.totalByDay().get(day) : ZERO)
                    : adData.byDaySkuSum().getOrDefault(day, ZERO);
            BigDecimal dAdUsd = dayAdRaw.negate();

            BigDecimal dStorageUsd = storageActual.byDay().getOrDefault(day, ZERO).negate().add(dEstStorageUsd);

            BigDecimal dNetUsd = dRevUsd.add(dRefundUsd).add(dCommUsd).add(dWfsUsd).add(dAdUsd)
                    .add(dStorageUsd).add(dReimbUsd).add(dDispUsd).add(dOtherUsd);
            BigDecimal dNetCny = dNetUsd.multiply(fx);

            BigDecimal dayOffsiteCny;
            if (!isZero(totalRevUsd)) {
                dayOffsiteCny = offsiteTotalCny.multiply(dRevUsd.divide(totalRevUsd, 8, RoundingMode.HALF_UP));
            } else {
                dayOffsiteCny = offsiteTotalCny.divide(BigDecimal.valueOf(effectiveDays), 8, RoundingMode.HALF_UP);
            }
            BigDecimal dProfCny = dNetCny.subtract(dPurCny).subtract(dFlCny).subtract(dayOffsiteCny);
            BigDecimal dRevCny = dRevUsd.multiply(fx);
            BigDecimal dMargin = !isZero(dRevCny) ? dProfCny.divide(dRevCny, 4, RoundingMode.HALF_UP) : ZERO;

            dailyPoints.add(new DailyPoint(
                    day,
                    dQty,
                    scale2(dRevUsd),
                    scale2(dRevCny),
                    scale2(dRefundUsd.abs()),
                    scale2(dCommUsd.abs()),
                    scale2(dWfsUsd.abs()),
                    scale2(dAdUsd.abs()),
                    scale2(dStorageUsd.abs()),
                    scale2(dNetUsd),
                    scale2(dNetCny),
                    scale2(dPurCny),
                    scale2(dFlCny),
                    scale2(dayOffsiteCny),
                    scale2(dProfCny),
                    dMargin,
                    dayAdCovered,
                    wfsActual.coverage().covers(day),
                    storageActual.coverage().covers(day),
                    dayReturnCovered
            ));
        }

        BigDecimal revCny = sRevUsd.multiply(fx);
        BigDecimal settlementRatio = !isZero(sRevUsd) ? sNetUsd.divide(sRevUsd, 6, RoundingMode.HALF_UP) : ZERO;
        BigDecimal profitMargin = !isZero(revCny) ? sProfCny.divide(revCny, 6, RoundingMode.HALF_UP) : ZERO;
        String periodLabel = formatPeriod(effStart, effEnd) + " · " + effectiveDays + "天";

        EstimatedStore store = new EstimatedStore(
                accountCode,
                companyName,
                effEnd.getYear(),
                monthTag,
                periodLabel,
                scale4(fx),
                scale2(sRevUsd),
                scale2(sRefundUsd),
                scale2(sCommUsd),
                scale2(sWfsUsd),
                scale2(sAdUsd),
                scale2(sStorageUsd),
                scale2(sReimbUsd),
                scale2(sDispUsd),
                ZERO,
                scale2(sOtherUsd),
                scale2(sNetUsd),
                settlementRatio,
                scale2(sNetCny),
                scale2(sPurCny),
                scale2(sFlCny),
                scale2(sOffCny),
                scale2(sProfCny),
                profitMargin,
                sQty,
                sRefQty,
                sRetQty
        );

        return new CustomRangeResult(
                reqStart,
                reqEnd,
                effStart,
                effEnd,
                requestedDays,
                effectiveDays,
                excludedUnsettledAdDays,
                onlySettledAdDays,
                preferManualOnLowSample,
                minSoldSample,
                lowSampleFallbackSkuCount,
                earliestOrderDate,
                latestOrderDate,
                latestAdDate,
                wfsThrough,
                storageThrough,
                returnThrough,
                cal.calibrationMonths(),
                scale4(cal.defaultExchangeRate()),
                scale4(fx),
                scale2(offsiteTotalCny),
                wfsActual.coverage().days() > 0,
                storageActual.coverage().days() > 0,
                returnCoveredDays > 0,
                adCoveredDays,
                wfsActual.coverage().days(),
                storageActual.coverage().days(),
                returnCoveredDays,
                store,
                styleRows,
                dailyPoints,
                null
        );
    }

    private CustomRangeResult emptyCustomResult(
            LocalDate reqStart, LocalDate reqEnd, int requestedDays, int excludedUnsettledAdDays,
            boolean onlySettledAdDays, boolean preferManualOnLowSample, int minSoldSample,
            LocalDate earliestOrderDate, LocalDate latestOrderDate, LocalDate latestAdDate,
            LocalDate wfsThrough, LocalDate storageThrough, LocalDate returnThrough, Calibration cal, BigDecimal fx,
            BigDecimal offsiteTotalCny, String emptyReason
    ) {
        return new CustomRangeResult(
                reqStart, reqEnd, null, null, requestedDays, 0, excludedUnsettledAdDays,
                onlySettledAdDays, preferManualOnLowSample, minSoldSample, 0,
                earliestOrderDate, latestOrderDate, latestAdDate, wfsThrough, storageThrough, returnThrough,
                cal.calibrationMonths(), scale4(cal.defaultExchangeRate()), scale4(fx), scale2(offsiteTotalCny),
                false, false, false, 0, 0, 0, 0,
                null, List.of(), List.of(), emptyReason
        );
    }

    private static SkuCostResult computeSupplyCost(
            BigDecimal qty, BigDecimal revUsd, BigDecimal unitRefRate,
            AssumptionCost pa, SkuCalibration sc, Calibration cal, BigDecimal fx
    ) {
        boolean historyPurchase = sc != null && sc.qty() >= 15 && positive(sc.purchaseUnitCny());
        boolean historyFirstLeg = sc != null && sc.qty() >= 15 && positive(sc.firstLegUnitCny());
        BigDecimal paidUnits = qty.multiply(ONE.subtract(unitRefRate.multiply(REFUND_COST_RECOVERY_RATE)));
        BigDecimal revCny = revUsd.multiply(fx);

        BigDecimal purCny;
        boolean usedAssumptionPurchase = false;
        boolean usedHistoryPurchase = false;
        if (pa != null && positive(pa.purchaseCost())) {
            purCny = paidUnits.multiply(pa.purchaseCost());
            usedAssumptionPurchase = true;
        } else if (historyPurchase) {
            purCny = qty.multiply(sc.purchaseUnitCny());
            usedHistoryPurchase = true;
        } else {
            purCny = revCny.multiply(cal.storePurchaseRate());
        }

        // First-leg freight: prefer finalized finance settled unit freight when available (15+ units),
        // because actual warehouse freight is materially tighter than initial rough launch estimates.
        BigDecimal flCny;
        boolean usedHistoryFirstLeg = false;
        if (historyFirstLeg) {
            flCny = qty.multiply(sc.firstLegUnitCny());
            usedHistoryFirstLeg = true;
        } else if (pa != null && pa.firstLeg() != null && pa.firstLeg().signum() >= 0) {
            flCny = qty.multiply(pa.firstLeg());
        } else {
            flCny = revCny.multiply(cal.storeFirstLegRate());
        }

        String basis;
        if (usedAssumptionPurchase && usedHistoryFirstLeg) {
            basis = "ASSUMPTION_FINANCE_FREIGHT";
        } else if (usedAssumptionPurchase) {
            basis = "PROFIT_ASSUMPTION";
        } else if (usedHistoryPurchase) {
            basis = "FINANCE_HIST";
        } else {
            basis = "STORE_FALLBACK";
        }
        return new SkuCostResult(purCny, flCny, basis);
    }

    private static DateRange customRange(EstimateOptions options, LocalDate firstPendingDay, LocalDate lastOrderDay) {
        if (options == null || options.targetEstimateMonth() == null
                || options.customStartDate() == null || options.customEndDate() == null) {
            return null;
        }
        LocalDate start = later(firstPendingDay, earlier(options.customStartDate(), options.customEndDate()));
        LocalDate end = earlier(lastOrderDay, later(options.customStartDate(), options.customEndDate()));
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("自定义账期与可用的未结账订单日期没有交集");
        }
        return new DateRange(start, end);
    }

    private EstimatedCycle computeCycle(
            String reportMonth,
            String accountCode,
            String companyName,
            LocalDate startDate,
            LocalDate endDate,
            LocalDate plannedEnd,
            int elapsedDays,
            int plannedDays,
            String stage,
            SourceCutoffs sourceCutoffs,
            Calibration cal,
            BigDecimal fx,
            BigDecimal offsiteTotalCny
    ) {
        WfsActuals wfsActual = loadWfsActuals(startDate, endDate);
        StorageActuals storageActual = loadStorageActuals(startDate, endDate);
        ReturnActuals returnActual = loadReturnActuals(startDate, endDate);
        Map<String, OrderAgg> ordersBySku = loadLiveOrders(startDate, endDate,
                wfsActual.coverage(), storageActual.coverage(), returnActual.coverage(),
                cal.commissionRules(), cal.itemsBySku());
        Map<String, BigDecimal> adsBySku = loadLiveAdsBySku(startDate, endDate);
        BigDecimal totalLiveAds = loadLiveAdsTotal(startDate, endDate);
        int adCoveredDays = countAdCoveredDays(startDate, endDate);

        if (ordersBySku.isEmpty() && adsBySku.isEmpty() && isZero(totalLiveAds) && isZero(offsiteTotalCny)
                && wfsActual.bySku().isEmpty() && storageActual.bySku().isEmpty() && returnActual.bySku().isEmpty()) {
            return null;
        }

        Set<String> allSkus = new LinkedHashSet<>(ordersBySku.keySet());
        allSkus.addAll(adsBySku.keySet());
        allSkus.addAll(wfsActual.bySku().keySet());
        allSkus.addAll(storageActual.bySku().keySet());
        allSkus.addAll(returnActual.bySku().keySet());

        BigDecimal totalRevUsd = ordersBySku.values().stream()
                .map(OrderAgg::revUsd)
                .reduce(ZERO, BigDecimal::add);
        BigDecimal sumAttributedAds = adsBySku.values().stream().reduce(ZERO, BigDecimal::add);
        BigDecimal unattributedAds = adCoveredDays > 0 ? totalLiveAds.subtract(sumAttributedAds) : ZERO;
        if (isZero(totalRevUsd) && (!isZero(unattributedAds) || !isZero(offsiteTotalCny))) {
            allSkus.add(UNASSIGNED_STYLE);
        }

        int returnCoveredDays = returnActual.coverage().days();
        boolean allDaysReturnCovered = returnCoveredDays == elapsedDays;

        List<EstimatedStyle> styleRows = new ArrayList<>();
        BigDecimal sRevUsd = ZERO;
        BigDecimal sRefundUsd = ZERO;
        BigDecimal sCommUsd = ZERO;
        BigDecimal sWfsUsd = ZERO;
        BigDecimal sAdUsd = ZERO;
        BigDecimal sStorageUsd = ZERO;
        BigDecimal sReimbUsd = ZERO;
        BigDecimal sDispUsd = ZERO;
        BigDecimal sOtherUsd = ZERO;
        BigDecimal sNetUsd = ZERO;
        BigDecimal sNetCny = ZERO;
        BigDecimal sPurCny = ZERO;
        BigDecimal sFlCny = ZERO;
        BigDecimal sOffCny = ZERO;
        BigDecimal sProfCny = ZERO;
        int sQty = 0;
        int sRefQty = 0;
        int sRetQty = 0;

        for (String sku : allSkus) {
            OrderAgg o = ordersBySku.getOrDefault(sku, OrderAgg.EMPTY);
            int qty = o.qty().setScale(0, RoundingMode.HALF_UP).intValue();
            BigDecimal revUsd = o.revUsd();
            BigDecimal revShare = !isZero(totalRevUsd) ? revUsd.divide(totalRevUsd, 8, RoundingMode.HALF_UP) : ZERO;
            BigDecimal aspUsd = safeDiv(revUsd, o.qty());

            SkuCalibration sc = cal.bySku().get(sku);
            AssumptionCost pa = cal.assumptions().get(sku);
            BigDecimal prodDeliveryFee = cal.productDeliveryFees().get(sku);

            RefundRates refundRates = refundRates(sku, sc, pa, cal);
            BigDecimal refAmtRate = refundRates.amount();
            BigDecimal unitRefRate = refundRates.units();

            ReturnSkuAgg retAgg = returnActual.bySku().getOrDefault(sku, ReturnSkuAgg.EMPTY);
            BigDecimal returnUnitPrice = resolveReturnUnitPrice(aspUsd, sc, retAgg);
            BigDecimal actualRefundUsd = retAgg.preTaxUsd(returnUnitPrice);
            BigDecimal actualRefundQty = retAgg.qty();
            BigDecimal estRefundUsd = o.revWithoutReturns().multiply(refAmtRate);
            BigDecimal estRefundQty = o.qtyWithoutReturns().multiply(unitRefRate);
            BigDecimal refundUsd = actualRefundUsd.add(estRefundUsd).negate();
            int refundQty = actualRefundQty.add(estRefundQty).setScale(0, RoundingMode.HALF_UP).intValue();
            int returnQty = returnCoveredDays > 0
                    ? actualRefundQty.add(o.qtyWithoutReturns().multiply(cal.storeReturnRate())).setScale(0, RoundingMode.HALF_UP).intValue()
                    : BigDecimal.valueOf(qty).multiply(cal.storeReturnRate()).setScale(0, RoundingMode.HALF_UP).intValue();

            BigDecimal effectiveCommRate = !isZero(revUsd)
                    ? safeDiv(o.grossCommission(), revUsd)
                    : standardCommissionRate(returnUnitPrice);
            BigDecimal actualRefundedComm = actualRefundUsd.multiply(effectiveCommRate);
            BigDecimal estRefundedComm = o.grossCommWithoutReturns().multiply(refAmtRate);
            BigDecimal commUsd = o.grossCommission().subtract(actualRefundedComm).subtract(estRefundedComm).negate();

            String skuRefundBasis = allDaysReturnCovered
                    ? "ACTUAL_RETURN"
                    : (returnCoveredDays > 0 ? "ACTUAL_PLUS_RATE" : refundRates.basis());

            WfsSkuFee wf = wfsActual.bySku().getOrDefault(sku, WfsSkuFee.ZERO_FEE);
            BigDecimal wfsUnit = estimatedWfsUnit(prodDeliveryFee, pa, sc, unitRefRate, cal.storeWfsUnitFeeUsd());
            BigDecimal wfsUsd = wf.wfsFeeUsd().subtract(o.qtyWithoutWfs().multiply(wfsUnit));
            BigDecimal reimbUsd = wf.reimbUsd();
            BigDecimal dispUsd = wf.disposalUsd();
            BigDecimal otherUsd = wf.otherUsd();

            // 4. Live Ad Spend (exact SKU ad spend + finance-style revenue-share apportionment of any unattributed diff)
            BigDecimal skuAd = adsBySku.getOrDefault(sku, ZERO).add(
                    isZero(totalRevUsd) && UNASSIGNED_STYLE.equals(sku) ? unattributedAds : unattributedAds.multiply(revShare));
            BigDecimal adUsd = skuAd.negate();

            BigDecimal storageUsd = storageActual.bySku().getOrDefault(sku, ZERO)
                    .add(o.revWithoutStorage().multiply(cal.storeStorageRate())).negate();

            // 6. Net Settlement USD & CNY
            BigDecimal netUsd = revUsd.add(refundUsd).add(commUsd).add(wfsUsd).add(adUsd)
                    .add(storageUsd).add(reimbUsd).add(dispUsd).add(otherUsd);
            BigDecimal netCny = netUsd.multiply(fx);

            // 7. Purchase Cost & First-Leg Cost CNY (aligned with finance: 0% return recovery, finance-settled first-leg priority)
            SkuCostResult costResult = computeSupplyCost(o.qty(), revUsd, unitRefRate, pa, sc, cal, fx);
            BigDecimal purCny = costResult.purchaseCny();
            BigDecimal flCny = costResult.firstLegCny();
            String costBasis = costResult.costBasis();

            // 8. Optional user-entered offsite fee apportioned by revenue share
            BigDecimal skuOffsiteCny = isZero(totalRevUsd) && UNASSIGNED_STYLE.equals(sku)
                    ? offsiteTotalCny : offsiteTotalCny.multiply(revShare);
            BigDecimal profitCny = netCny.subtract(purCny).subtract(flCny).subtract(skuOffsiteCny);

            styleRows.add(new EstimatedStyle(
                    reportMonth,
                    sku,
                    scale4(fx),
                    scale2(aspUsd),
                    qty,
                    scale2(revUsd),
                    refundQty,
                    scale2(refundUsd),
                    returnQty,
                    scale2(wfsUsd),
                    scale2(commUsd),
                    ZERO,
                    scale2(adUsd),
                    scale2(storageUsd),
                    scale2(reimbUsd),
                    scale2(dispUsd),
                    scale2(otherUsd),
                    scale2(netUsd),
                    scale2(netCny),
                    scale2(purCny),
                    scale2(flCny),
                    scale2(skuOffsiteCny),
                    scale2(profitCny),
                    costBasis,
                    skuRefundBasis,
                    o.commissionBasis()
            ));

            sQty += qty;
            sRefQty += refundQty;
            sRetQty += returnQty;
            sRevUsd = sRevUsd.add(revUsd);
            sRefundUsd = sRefundUsd.add(refundUsd);
            sCommUsd = sCommUsd.add(commUsd);
            sWfsUsd = sWfsUsd.add(wfsUsd);
            sAdUsd = sAdUsd.add(adUsd);
            sStorageUsd = sStorageUsd.add(storageUsd);
            sReimbUsd = sReimbUsd.add(reimbUsd);
            sDispUsd = sDispUsd.add(dispUsd);
            sOtherUsd = sOtherUsd.add(otherUsd);
            sNetUsd = sNetUsd.add(netUsd);
            sNetCny = sNetCny.add(netCny);
            sPurCny = sPurCny.add(purCny);
            sFlCny = sFlCny.add(flCny);
            sOffCny = sOffCny.add(skuOffsiteCny);
            sProfCny = sProfCny.add(profitCny);
        }

        BigDecimal revCny = sRevUsd.multiply(fx);
        BigDecimal settlementRatio = !isZero(sRevUsd) ? sNetUsd.divide(sRevUsd, 6, RoundingMode.HALF_UP) : ZERO;
        BigDecimal profitMargin = !isZero(revCny) ? sProfCny.divide(revCny, 6, RoundingMode.HALF_UP) : ZERO;

        String periodLabel = formatPeriod(startDate, endDate)
                + (STAGE_IN_PROGRESS.equals(stage) ? " · " + elapsedDays + "/" + plannedDays + "天" : "");

        EstimatedStore store = new EstimatedStore(
                accountCode,
                companyName,
                YearMonth.parse(reportMonth).getYear(),
                reportMonth,
                periodLabel,
                scale4(fx),
                scale2(sRevUsd),
                scale2(sRefundUsd),
                scale2(sCommUsd),
                scale2(sWfsUsd),
                scale2(sAdUsd),
                scale2(sStorageUsd),
                scale2(sReimbUsd),
                scale2(sDispUsd),
                ZERO,
                scale2(sOtherUsd),
                scale2(sNetUsd),
                settlementRatio,
                scale2(sNetCny),
                scale2(sPurCny),
                scale2(sFlCny),
                scale2(sOffCny),
                scale2(sProfCny),
                profitMargin,
                sQty,
                sRefQty,
                sRetQty
        );

        return new EstimatedCycle(
                reportMonth,
                periodLabel,
                startDate,
                endDate,
                plannedEnd,
                elapsedDays,
                plannedDays,
                stage,
                sourceCutoffs.orders(),
                sourceCutoffs.ads(),
                cal.calibrationMonths(),
                scale4(cal.defaultExchangeRate()),
                scale4(fx),
                scale2(offsiteTotalCny),
                wfsActual.coverage().days() > 0,
                storageActual.coverage().days() > 0,
                returnCoveredDays > 0,
                adCoveredDays,
                wfsActual.coverage().days(),
                storageActual.coverage().days(),
                returnCoveredDays,
                sourceCutoffs.wfs(),
                sourceCutoffs.storage(),
                sourceCutoffs.returns(),
                store,
                styleRows
        );
    }

    private static RefundRates refundRates(String sku, SkuCalibration sc, AssumptionCost pa, Calibration cal) {
        return refundRates(sku, sc, pa, cal, false, DEFAULT_MIN_REFUND_SOLD_SAMPLE);
    }

    private static RefundRates refundRates(
            String sku, SkuCalibration sc, AssumptionCost pa, Calibration cal,
            boolean preferManualOnLowSample, int minSoldSample
    ) {
        BigDecimal manual = pa == null ? null : pa.refundRate();
        if (pa != null && pa.preferManualRefundRate() && validRate(manual)) {
            return new RefundRates(manual, manual, "MANUAL");
        }
        RefundRateService.ParentRefundStat stat = cal.refundStatsBySku().get(sku);
        BigDecimal cumulative = stat == null ? null : stat.rate();
        if (validRate(cumulative)) {
            if (preferManualOnLowSample && stat.soldUnits() < minSoldSample && validRate(manual)) {
                return new RefundRates(manual, manual, "MANUAL_LOW_SAMPLE");
            }
            return new RefundRates(cumulative, cumulative, "CUMULATIVE");
        }
        boolean styleAmount = sc != null && sc.revUsd().compareTo(MIN_HISTORICAL_REVENUE) >= 0
                && validRate(sc.refundAmountRate());
        boolean styleUnits = sc != null && sc.qty() >= 15 && validRate(sc.unitRefundRate());
        if (!styleAmount && !styleUnits && validRate(manual)) {
            return new RefundRates(manual, manual, "MANUAL_FALLBACK");
        }
        if (preferManualOnLowSample && sc != null && sc.qty() < minSoldSample && validRate(manual)) {
            return new RefundRates(manual, manual, "MANUAL_LOW_SAMPLE");
        }
        BigDecimal amount = styleAmount ? sc.refundAmountRate() : cal.storeRefundAmountRate();
        BigDecimal units = styleUnits ? sc.unitRefundRate() : cal.storeUnitRefundRate();
        String basis = styleAmount && styleUnits ? "FINANCE_HIST"
                : (styleAmount || styleUnits ? "FINANCE_STORE_MIX" : "STORE_FALLBACK");
        return new RefundRates(amount, units, basis);
    }

    private static BigDecimal estimatedWfsUnit(BigDecimal catalogFee, AssumptionCost pa, SkuCalibration sc,
                                               BigDecimal refundRate, BigDecimal accountFee) {
        BigDecimal baseFee = pa != null && positive(pa.deliveryFee()) ? pa.deliveryFee() : catalogFee;
        if (positive(baseFee)) {
            return baseFee.multiply(ONE.add(refundRate.multiply(NEW_SKU_RETURN_WFS_FACTOR)));
        }
        return sc != null && sc.qty() >= 15 && positive(sc.wfsUnitFeeUsd()) ? sc.wfsUnitFeeUsd() : accountFee;
    }

    private Calibration buildCalibration(BigDecimal latestFinalExchangeRate) {
        // Latest 3 finalized finance months that have style details
        List<String> calMonths = jdbc.queryForList("""
                select report_month
                  from wm_ads_finance_store_monthly
                 where has_style_detail = true
                 order by report_month desc
                 limit 3
                """, String.class);
        List<String> chronological = new ArrayList<>(calMonths);
        chronological.sort(Comparator.naturalOrder());

        // Assign recency weights (newest = 3, middle = 2, oldest = 1)
        Map<String, BigDecimal> monthWeight = new HashMap<>();
        int n = chronological.size();
        for (int i = 0; i < n; i++) {
            monthWeight.put(chronological.get(i), BigDecimal.valueOf(i + 1L));
        }

        // Store-level weighted calibration
        BigDecimal wRev = ZERO, wRevCny = ZERO, wRefUsd = ZERO, wWfs = ZERO, wSto = ZERO;
        BigDecimal wPur = ZERO, wFl = ZERO;
        BigDecimal wQty = ZERO, wRefQty = ZERO, wRetQty = ZERO;

        if (!chronological.isEmpty()) {
            String inClause = String.join(",", chronological.stream().map(m -> "'" + m + "'").toList());
            List<Map<String, Object>> storeRows = jdbc.queryForList(
                    "select report_month, exchange_rate, sales_revenue_usd, refund_usd, wfs_fee_usd, "
                            + "storage_fee_usd, "
                            + "purchase_cost_cny, first_leg_freight_cny, sales_qty, refund_qty, return_qty "
                            + "from wm_ads_finance_store_monthly where report_month in (" + inClause + ")");
            for (Map<String, Object> r : storeRows) {
                BigDecimal w = monthWeight.getOrDefault((String) r.get("report_month"), ONE);
                BigDecimal rev = bd(r.get("sales_revenue_usd"));
                BigDecimal fx = bd(r.get("exchange_rate"));
                wRev = wRev.add(rev.multiply(w));
                wRevCny = wRevCny.add(rev.multiply(fx).multiply(w));
                wRefUsd = wRefUsd.add(bd(r.get("refund_usd")).abs().multiply(w));
                wWfs = wWfs.add(bd(r.get("wfs_fee_usd")).abs().multiply(w));
                wSto = wSto.add(bd(r.get("storage_fee_usd")).abs().multiply(w));
                wPur = wPur.add(bd(r.get("purchase_cost_cny")).multiply(w));
                wFl = wFl.add(bd(r.get("first_leg_freight_cny")).multiply(w));
                wQty = wQty.add(bd(r.get("sales_qty")).multiply(w));
                wRefQty = wRefQty.add(bd(r.get("refund_qty")).multiply(w));
                wRetQty = wRetQty.add(bd(r.get("return_qty")).multiply(w));
            }
        }

        // Per-SKU weighted calibration across those latest 3 style months
        Map<String, SkuAcc> skuAccs = new HashMap<>();
        if (!chronological.isEmpty()) {
            String inClause = String.join(",", chronological.stream().map(m -> "'" + m + "'").toList());
            List<Map<String, Object>> styleRows = jdbc.queryForList(
                    "select report_month, parent_sku, sales_qty, sales_revenue_usd, refund_qty, refund_usd, "
                            + "wfs_fee_usd, purchase_cost_cny, first_leg_cost_cny "
                            + "from wm_ads_finance_style_monthly where report_month in (" + inClause + ")");
            for (Map<String, Object> r : styleRows) {
                String sku = String.valueOf(r.get("parent_sku")).trim().toUpperCase(Locale.ROOT);
                BigDecimal w = monthWeight.getOrDefault((String) r.get("report_month"), ONE);
                SkuAcc acc = skuAccs.computeIfAbsent(sku, ignored -> new SkuAcc());
                int rawQty = bd(r.get("sales_qty")).intValue();
                acc.rawQty += rawQty;
                acc.rawRev = acc.rawRev.add(bd(r.get("sales_revenue_usd")));
                acc.wQty = acc.wQty.add(BigDecimal.valueOf(rawQty).multiply(w));
                acc.wRev = acc.wRev.add(bd(r.get("sales_revenue_usd")).multiply(w));
                acc.wRefQty = acc.wRefQty.add(bd(r.get("refund_qty")).multiply(w));
                acc.wRefUsd = acc.wRefUsd.add(bd(r.get("refund_usd")).abs().multiply(w));
                acc.wWfsUsd = acc.wWfsUsd.add(bd(r.get("wfs_fee_usd")).abs().multiply(w));
                acc.wPurCny = acc.wPurCny.add(bd(r.get("purchase_cost_cny")).multiply(w));
                acc.wFlCny = acc.wFlCny.add(bd(r.get("first_leg_cost_cny")).multiply(w));
            }
        }

        Map<String, SkuCalibration> bySku = new HashMap<>();
        for (Map.Entry<String, SkuAcc> entry : skuAccs.entrySet()) {
            SkuAcc a = entry.getValue();
            BigDecimal refAmtRate = safeDiv(a.wRefUsd, a.wRev);
            BigDecimal unitRefRate = safeDiv(a.wRefQty, a.wQty);
            BigDecimal wfsUnit = safeDiv(a.wWfsUsd, a.wQty);
            BigDecimal purUnit = safeDiv(a.wPurCny, a.wQty);
            BigDecimal flUnit = safeDiv(a.wFlCny, a.wQty).max(ZERO);
            bySku.put(entry.getKey(), new SkuCalibration(
                    a.rawQty, a.rawRev, refAmtRate, unitRefRate, wfsUnit, purUnit, flUnit));
        }

        Map<String, AssumptionCost> assumptions = loadProfitAssumptions();
        Map<String, BigDecimal> productDeliveryFees = loadProductDeliveryFees();
        Map<String, List<FinanceCommissionRuleService.Rule>> approvedRules = commissionRules.loadApprovedRules();
        Map<String, String> itemsBySku = approvedRules.isEmpty() ? Map.of() : loadProductItemIds();

        BigDecimal fx = (latestFinalExchangeRate != null && latestFinalExchangeRate.compareTo(ZERO) > 0)
                ? latestFinalExchangeRate : DEFAULT_FX;

        return new Calibration(
                chronological,
                fx,
                safeDiv(wRefUsd, wRev).max(ZERO).min(ONE),
                safeDiv(wRefQty, wQty).max(ZERO).min(ONE),
                safeDiv(wRetQty, wQty).max(ZERO).min(ONE),
                safeDiv(wWfs, wQty),
                safeDiv(wSto, wRev),
                safeDiv(wPur, wRevCny).max(ZERO),
                safeDiv(wFl, wRevCny).max(ZERO),
                bySku,
                assumptions,
                productDeliveryFees,
                loadRefundRateStats(),
                approvedRules,
                itemsBySku
        );
    }

    private Map<String, OrderAgg> loadLiveOrders(LocalDate startDate, LocalDate endDate,
                                                Coverage wfsCoverage, Coverage storageCoverage,
                                                Coverage returnCoverage,
                                                Map<String, List<FinanceCommissionRuleService.Rule>> approved,
                                                Map<String, String> itemsBySku) {
        return loadLiveOrdersWithDaily(startDate, endDate, wfsCoverage, storageCoverage, returnCoverage, approved, itemsBySku).bySku();
    }

    private LiveOrderData loadLiveOrdersWithDaily(LocalDate startDate, LocalDate endDate,
                                                  Coverage wfsCoverage, Coverage storageCoverage,
                                                  Coverage returnCoverage,
                                                  Map<String, List<FinanceCommissionRuleService.Rule>> approved,
                                                  Map<String, String> itemsBySku) {
        Map<String, OrderAgg> map = new LinkedHashMap<>();
        Map<LocalDate, Map<String, OrderAgg>> byDayAndSku = new LinkedHashMap<>();
        try {
            jdbc.query("""
                    select o.order_date, upper(trim(o.parent_sku)) as parent_sku, upper(trim(o.sku)) as seller_sku,
                           coalesce(sum(o.quantity), 0) as qty, o.item_cost as unit_price
                      from wm_ads_order_record_valid o
                      join wm_ads_import_file f on f.id = o.import_file_id and f.active = true
                     where o.order_date between ? and ?
                       and o.parent_sku is not null and trim(o.parent_sku) <> ''
                     group by o.order_date, upper(trim(o.parent_sku)), upper(trim(o.sku)), o.item_cost
                    """, rs -> {
                String sku = rs.getString("parent_sku");
                LocalDate day = rs.getDate("order_date").toLocalDate();
                BigDecimal qty = bd(rs.getBigDecimal("qty"));
                BigDecimal unitPrice = bd(rs.getBigDecimal("unit_price"));
                BigDecimal revenue = qty.multiply(unitPrice);
                String sellerSku = rs.getString("seller_sku");
                String itemId = sellerSku == null ? "" : itemsBySku.getOrDefault(sellerSku, "");
                var approvedRate = FinanceCommissionRuleService.matchRate(approved, itemId, day, unitPrice);
                BigDecimal commissionRate = approvedRate.orElseGet(() -> standardCommissionRate(unitPrice));
                BigDecimal commission = unitPrice.multiply(commissionRate)
                        .setScale(2, RoundingMode.HALF_UP).multiply(qty);
                boolean retCov = returnCoverage.covers(day);
                OrderAgg row = new OrderAgg(qty, revenue, commission, approvedRate.isPresent() ? qty : ZERO,
                        wfsCoverage.covers(day) ? ZERO : qty, storageCoverage.covers(day) ? ZERO : revenue,
                        retCov ? ZERO : revenue, retCov ? ZERO : qty, retCov ? ZERO : commission);
                map.merge(sku, row, OrderAgg::plus);
                byDayAndSku.computeIfAbsent(day, ignored -> new LinkedHashMap<>()).merge(sku, row, OrderAgg::plus);
            }, Date.valueOf(startDate), Date.valueOf(endDate));
        } catch (DataAccessException ignored) {
            // Minimal test schemas may not include order tables
        }
        return new LiveOrderData(map, byDayAndSku);
    }

    private static BigDecimal standardCommissionRate(BigDecimal unitPrice) {
        if (unitPrice.compareTo(LOW_PRICE_THRESHOLD) <= 0) return LOW_PRICE_COMMISSION;
        if (unitPrice.compareTo(MID_PRICE_THRESHOLD) <= 0) return MID_PRICE_COMMISSION;
        return HIGH_PRICE_COMMISSION;
    }

    private Map<String, BigDecimal> loadLiveAdsBySku(LocalDate startDate, LocalDate endDate) {
        Map<String, BigDecimal> map = new HashMap<>();
        try {
            jdbc.query("""
                    select upper(trim(parent_sku)) as parent_sku,
                           coalesce(sum(ad_spend), 0) as spend
                      from wm_ads_dashboard_ad_sku_daily
                     where report_date between ? and ?
                       and parent_sku is not null and trim(parent_sku) <> ''
                     group by upper(trim(parent_sku))
                    """, rs -> {
                String sku = rs.getString("parent_sku");
                if (sku != null && !sku.isBlank()) {
                    map.put(sku, bd(rs.getBigDecimal("spend")));
                }
            }, Date.valueOf(startDate), Date.valueOf(endDate));
        } catch (DataAccessException ignored) {
            // Minimal test schemas may not include ad summary tables
        }
        return map;
    }

    private BigDecimal loadLiveAdsTotal(LocalDate startDate, LocalDate endDate) {
        try {
            BigDecimal total = jdbc.queryForObject("""
                    select coalesce(sum(ad_spend), 0)
                      from wm_ads_dashboard_ad_daily
                     where report_date between ? and ?
                    """, BigDecimal.class, Date.valueOf(startDate), Date.valueOf(endDate));
            return total == null ? ZERO : total;
        } catch (DataAccessException ignored) {
            return ZERO;
        }
    }

    private int countAdCoveredDays(LocalDate startDate, LocalDate endDate) {
        try {
            Integer days = jdbc.queryForObject("""
                    select count(distinct report_date)
                      from wm_ads_dashboard_ad_daily
                     where report_date between ? and ?
                    """, Integer.class, Date.valueOf(startDate), Date.valueOf(endDate));
            return days == null ? 0 : days;
        } catch (DataAccessException ignored) {
            return 0;
        }
    }

    private LiveAdData loadLiveAdsWithDaily(LocalDate startDate, LocalDate endDate) {
        Map<String, BigDecimal> bySku = new HashMap<>();
        Map<LocalDate, BigDecimal> byDaySkuSum = new HashMap<>();
        try {
            jdbc.query("""
                    select report_date, upper(trim(parent_sku)) as parent_sku,
                           coalesce(sum(ad_spend), 0) as spend
                      from wm_ads_dashboard_ad_sku_daily
                     where report_date between ? and ?
                       and parent_sku is not null and trim(parent_sku) <> ''
                     group by report_date, upper(trim(parent_sku))
                    """, rs -> {
                String sku = rs.getString("parent_sku");
                Date d = rs.getDate("report_date");
                BigDecimal spend = bd(rs.getBigDecimal("spend"));
                if (sku != null && !sku.isBlank()) {
                    bySku.merge(sku, spend, BigDecimal::add);
                }
                if (d != null) {
                    byDaySkuSum.merge(d.toLocalDate(), spend, BigDecimal::add);
                }
            }, Date.valueOf(startDate), Date.valueOf(endDate));
        } catch (DataAccessException ignored) {
            // Minimal test schemas may not include ad summary tables
        }

        Map<LocalDate, BigDecimal> totalByDay = new LinkedHashMap<>();
        BigDecimal total = ZERO;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    select report_date, coalesce(sum(ad_spend), 0) as spend
                      from wm_ads_dashboard_ad_daily
                     where report_date between ? and ?
                     group by report_date
                    """, Date.valueOf(startDate), Date.valueOf(endDate));
            for (Map<String, Object> row : rows) {
                Date d = (Date) row.get("report_date");
                BigDecimal spend = bd(row.get("spend"));
                if (d != null) {
                    totalByDay.put(d.toLocalDate(), spend);
                }
                total = total.add(spend);
            }
        } catch (DataAccessException ignored) {
            // Minimal test schemas may not include ad summary tables
        }
        return new LiveAdData(bySku, byDaySkuSum, totalByDay, total, totalByDay.size());
    }

    private WfsActuals loadWfsActuals(LocalDate startDate, LocalDate endDate) {
        try {
            Set<LocalDate> days = new LinkedHashSet<>();
            jdbc.query("""
                    select distinct period_start, period_end
                      from wm_ads_wfs_fulfillment_fee
                     where period_start <= ? and period_end >= ? and txn_date is not null
                    """, rs -> {
                DateRange period = new DateRange(rs.getDate("period_start").toLocalDate(),
                        rs.getDate("period_end").toLocalDate());
                period.addDays(days, startDate, endDate);
            }, Date.valueOf(endDate), Date.valueOf(startDate));

            List<Map<String, Object>> rows = jdbc.queryForList("""
                    select upper(trim(coalesce(parent_sku, ''))) as parent_sku,
                           txn_date, transaction_type,
                           coalesce(sum(net_payable), 0) as net_payable
                      from wm_ads_wfs_fulfillment_fee
                     where txn_date between ? and ?
                     group by upper(trim(coalesce(parent_sku, ''))), txn_date, transaction_type
                    """, Date.valueOf(startDate), Date.valueOf(endDate));

            Map<String, BigDecimal[]> bySkuRaw = new HashMap<>();
            Map<LocalDate, BigDecimal[]> byDayRaw = new HashMap<>();
            for (Map<String, Object> r : rows) {
                String sku = feeParent((String) r.get("parent_sku"));
                String type = String.valueOf(r.get("transaction_type"));
                BigDecimal payable = bd(r.get("net_payable")); // positive = fee charged to seller, negative = credit to seller
                BigDecimal signedPnl = payable.negate();
                Date txnDateSql = (Date) r.get("txn_date");
                LocalDate txnDay = txnDateSql == null ? null : txnDateSql.toLocalDate();

                int slot;
                if ("FulfillmentFee".equalsIgnoreCase(type)
                        || "ReturnProcessingFee".equalsIgnoreCase(type)
                        || "DiscountAdjustment".equalsIgnoreCase(type)) {
                    slot = 0; // wfsFeeUsd (matches finalized finance WFS delivery/return/discount adjustments)
                    if (txnDay != null) days.add(txnDay);
                } else if ("LostInventory".equalsIgnoreCase(type)
                        || "FoundInventory".equalsIgnoreCase(type)
                        || "DamageInWarehouse".equalsIgnoreCase(type)
                        || "Refund".equalsIgnoreCase(type)
                        || "Charge".equalsIgnoreCase(type)) {
                    slot = 1; // reimbUsd (matches finalized finance inventory reimbursement column to the cent)
                } else if ("RC_InventoryDisposalFee".equalsIgnoreCase(type)
                        || "InventoryDisposalOrder".equalsIgnoreCase(type)) {
                    slot = 2; // dispUsd
                } else if ("StorageFee".equalsIgnoreCase(type) || "LongTermStorageFee".equalsIgnoreCase(type)) {
                    // Storage comes from the item-level storage report to avoid charging it twice.
                    continue;
                } else {
                    slot = 3; // remaining WFS miscellaneous adjustments
                }

                BigDecimal[] arr = bySkuRaw.computeIfAbsent(sku, ignored -> new BigDecimal[]{ZERO, ZERO, ZERO, ZERO});
                arr[slot] = arr[slot].add(signedPnl);
                if (txnDay != null) {
                    BigDecimal[] dayArr = byDayRaw.computeIfAbsent(txnDay, ignored -> new BigDecimal[]{ZERO, ZERO, ZERO, ZERO});
                    dayArr[slot] = dayArr[slot].add(signedPnl);
                }
            }
            Map<String, WfsSkuFee> bySku = new HashMap<>();
            bySkuRaw.forEach((k, v) -> bySku.put(k, new WfsSkuFee(v[0], v[1], v[2], v[3])));
            Map<LocalDate, WfsSkuFee> byDay = new HashMap<>();
            byDayRaw.forEach((k, v) -> byDay.put(k, new WfsSkuFee(v[0], v[1], v[2], v[3])));
            return new WfsActuals(bySku, byDay, new Coverage(days));
        } catch (DataAccessException ignored) {
            return new WfsActuals(Map.of(), Map.of(), Coverage.EMPTY);
        }
    }

    private StorageActuals loadStorageActuals(LocalDate startDate, LocalDate endDate) {
        try {
            Map<DateRange, StorageWindow> windows = new HashMap<>();
            jdbc.query("""
                    with ranked_storage as (
                        select period_start, period_end, parent_sku, final_storage_fee, imported_at,
                               row_number() over (
                                   partition by period_start, period_end,
                                                coalesce(nullif(upper(trim(sku)), ''), concat('#', id))
                                   order by imported_at desc, id desc
                               ) as row_rank
                          from wm_ads_wfs_storage_fee
                         where period_start <= ? and period_end >= ?
                    )
                    select period_start, period_end, upper(trim(coalesce(parent_sku, ''))) as parent_sku,
                           coalesce(sum(final_storage_fee), 0) as fee, max(imported_at) as latest_imported_at
                      from ranked_storage
                     where row_rank = 1
                     group by period_start, period_end, upper(trim(coalesce(parent_sku, '')))
                    """, rs -> {
                DateRange period = new DateRange(rs.getDate("period_start").toLocalDate(),
                        rs.getDate("period_end").toLocalDate());
                if (period.start().isAfter(period.end())) return;
                StorageWindow window = windows.computeIfAbsent(period, StorageWindow::new);
                window.addFee(feeParent(rs.getString("parent_sku")), bd(rs.getBigDecimal("fee")),
                        rs.getTimestamp("latest_imported_at"));
            }, Date.valueOf(endDate), Date.valueOf(startDate));

            // Only one report period contributes to a given day. Prefer the most recently uploaded period.
            List<StorageWindow> ordered = windows.values().stream()
                    .sorted(Comparator.comparing(StorageWindow::latestImport,
                                    Comparator.nullsLast(Comparator.reverseOrder()))
                            .thenComparingInt(w -> w.period.days())
                            .thenComparing(w -> w.period.start(), Comparator.reverseOrder()))
                    .toList();
            Set<LocalDate> days = new LinkedHashSet<>();
            Map<String, BigDecimal> bySku = new HashMap<>();
            Map<LocalDate, BigDecimal> byDay = new HashMap<>();
            for (StorageWindow window : ordered) {
                List<LocalDate> addedDays = window.period.addNewDays(days, startDate, endDate);
                if (addedDays.isEmpty()) continue;
                int appliedDays = addedDays.size();
                BigDecimal factor = BigDecimal.valueOf(appliedDays).divide(
                        BigDecimal.valueOf(window.period.days()), 12, RoundingMode.HALF_UP);
                BigDecimal dailyFactor = ONE.divide(
                        BigDecimal.valueOf(window.period.days()), 12, RoundingMode.HALF_UP);
                BigDecimal windowTotal = window.fees.values().stream().reduce(ZERO, BigDecimal::add);
                BigDecimal dailyTotal = windowTotal.multiply(dailyFactor);
                for (LocalDate d : addedDays) {
                    byDay.merge(d, dailyTotal, BigDecimal::add);
                }
                window.fees.forEach((sku, fee) -> bySku.merge(sku, fee.multiply(factor), BigDecimal::add));
            }
            return new StorageActuals(bySku, byDay, new Coverage(days));
        } catch (DataAccessException ignored) {
            return new StorageActuals(Map.of(), Map.of(), Coverage.EMPTY);
        }
    }

    private LocalDate queryReturnCoveredThrough() {
        List<DateRange> ranges = loadReturnCoveredRanges();
        LocalDate max = null;
        for (DateRange range : ranges) {
            if (max == null || range.end().isAfter(max)) {
                max = range.end();
            }
        }
        return max;
    }

    private List<DateRange> loadReturnCoveredRanges() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(ReturnQuerySupport.ACTIVE_RETURN_CTE + """
                    select report_month, max(request_date) as max_req_date
                      from active_return_rows
                     where report_month is not null
                     group by report_month
                     order by report_month asc
                    """);
            if (rows.isEmpty()) {
                return List.of();
            }
            List<DateRange> ranges = new ArrayList<>(rows.size());
            LocalDate latestMonth = null;
            for (Map<String, Object> row : rows) {
                Date rmSql = (Date) row.get("report_month");
                if (rmSql != null) {
                    LocalDate rm = rmSql.toLocalDate();
                    if (latestMonth == null || rm.isAfter(latestMonth)) {
                        latestMonth = rm;
                    }
                }
            }
            for (Map<String, Object> row : rows) {
                Date rmSql = (Date) row.get("report_month");
                if (rmSql == null) continue;
                LocalDate monthStart = YearMonth.from(rmSql.toLocalDate()).atDay(1);
                LocalDate monthEnd = YearMonth.from(monthStart).atEndOfMonth();
                Date maxReqSql = (Date) row.get("max_req_date");
                LocalDate maxReq = maxReqSql == null ? monthEnd : maxReqSql.toLocalDate();
                boolean fullMonth = (latestMonth != null && monthStart.isBefore(YearMonth.from(latestMonth).atDay(1)))
                        || !maxReq.isBefore(monthEnd.minusDays(2));
                LocalDate coveredEnd = fullMonth ? monthEnd : earlier(monthEnd, maxReq);
                if (!coveredEnd.isBefore(monthStart)) {
                    ranges.add(new DateRange(monthStart, coveredEnd));
                }
            }
            return ranges;
        } catch (DataAccessException ignored) {
            return List.of();
        }
    }

    private ReturnActuals loadReturnActuals(LocalDate startDate, LocalDate endDate) {
        List<DateRange> coveredRanges = loadReturnCoveredRanges();
        if (coveredRanges.isEmpty()) {
            return ReturnActuals.EMPTY;
        }
        Set<LocalDate> coveredDays = new LinkedHashSet<>();
        for (DateRange range : coveredRanges) {
            if (!range.end().isBefore(startDate) && !range.start().isAfter(endDate)) {
                range.addDays(coveredDays, startDate, endDate);
            }
        }
        if (coveredDays.isEmpty()) {
            return ReturnActuals.EMPTY;
        }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(ReturnQuerySupport.ACTIVE_RETURN_CTE + """
                    , item_parent as (
                        select item_id, min(upper(trim(parent_sku))) as parent_sku
                          from wm_ads_sku_mapping
                         where current_version = true
                           and item_id is not null and trim(item_id) <> ''
                           and parent_sku is not null and trim(parent_sku) <> ''
                         group by item_id
                    )
                    select upper(trim(coalesce(nullif(trim(r.parent_sku), ''), ip.parent_sku, ''))) as parent_sku,
                           r.request_date as txn_date,
                           coalesce(sum(r.quantity), 0) as ret_qty,
                           coalesce(sum(case when r.order_amount is not null and r.order_amount > 0 then r.order_amount else 0 end), 0) as order_amt_sum,
                           coalesce(sum(case when r.order_amount is not null and r.order_amount > 0 then r.quantity else 0 end), 0) as order_amt_qty,
                           coalesce(sum(coalesce(r.total_refund_amount, 0)), 0) as total_ref_amt
                      from active_return_rows r
                      left join item_parent ip on ip.item_id = r.item_id
                     where r.current_status = 'RETURN_INVOICED'
                       and lower(coalesce(r.refund_covered_by, '')) not like 'walmart%'
                       and r.request_date between ? and ?
                     group by upper(trim(coalesce(nullif(trim(r.parent_sku), ''), ip.parent_sku, ''))), r.request_date
                    """, Date.valueOf(startDate), Date.valueOf(endDate));

            Map<String, ReturnSkuAgg> bySku = new HashMap<>();
            Map<LocalDate, Map<String, ReturnSkuAgg>> byDayAndSku = new HashMap<>();
            for (Map<String, Object> r : rows) {
                Date txnSql = (Date) r.get("txn_date");
                if (txnSql == null) continue;
                LocalDate day = txnSql.toLocalDate();
                if (!coveredDays.contains(day)) continue;
                String sku = feeParent((String) r.get("parent_sku"));
                ReturnSkuAgg agg = new ReturnSkuAgg(
                        bd(r.get("ret_qty")),
                        bd(r.get("order_amt_sum")),
                        bd(r.get("order_amt_qty")),
                        bd(r.get("total_ref_amt"))
                );
                if (isZero(agg.qty())) continue;
                bySku.merge(sku, agg, ReturnSkuAgg::plus);
                byDayAndSku.computeIfAbsent(day, ignored -> new HashMap<>()).merge(sku, agg, ReturnSkuAgg::plus);
            }
            return new ReturnActuals(bySku, byDayAndSku, new Coverage(coveredDays));
        } catch (DataAccessException ignored) {
            return ReturnActuals.EMPTY;
        }
    }

    private static BigDecimal resolveReturnUnitPrice(BigDecimal periodAspUsd, SkuCalibration sc, ReturnSkuAgg retAgg) {
        if (positive(periodAspUsd)) {
            return periodAspUsd;
        }
        if (sc != null && sc.qty() > 0 && positive(sc.revUsd())) {
            return safeDiv(sc.revUsd(), BigDecimal.valueOf(sc.qty()));
        }
        if (retAgg != null && positive(retAgg.qty()) && positive(retAgg.totalRefundAmt())) {
            return safeDiv(retAgg.totalRefundAmt(), retAgg.qty().multiply(PRETAX_REFUND_DIVISOR));
        }
        return ZERO;
    }

    private Map<String, AssumptionCost> loadProfitAssumptions() {
        Map<String, AssumptionCost> map = new HashMap<>();
        try {
            jdbc.query("""
                    select upper(trim(parent_sku)) as parent_sku, purchase_cost, first_leg, delivery_fee,
                           refund_rate, prefer_manual_refund_rate
                      from wm_ads_profit_assumption
                    """, rs -> {
                String sku = rs.getString("parent_sku");
                if (sku != null && !sku.isBlank()) {
                    map.put(sku, new AssumptionCost(
                            rs.getBigDecimal("purchase_cost"),
                            rs.getBigDecimal("first_leg"),
                            rs.getBigDecimal("delivery_fee"),
                            rs.getBigDecimal("refund_rate"),
                            rs.getBoolean("prefer_manual_refund_rate")
                    ));
                }
            });
        } catch (DataAccessException ignored) {
            // Optional fallback table
        }
        return map;
    }

    private Map<String, String> loadProductItemIds() {
        Map<String, String> map = new HashMap<>();
        jdbc.query("""
                select upper(trim(sku)) as seller_sku, min(trim(product_id)) as item_id
                  from wm_ads_product_record
                 where current_version = true and product_id is not null and trim(product_id) <> ''
                 group by upper(trim(sku))
                having count(distinct trim(product_id)) = 1
                """, rs -> {
            map.put(rs.getString("seller_sku"), rs.getString("item_id"));
        });
        return map;
    }

    private Map<String, RefundRateService.ParentRefundStat> loadRefundRateStats() {
        try {
            Map<String, RefundRateService.ParentRefundStat> result = new HashMap<>();
            refundRateService.statsByParent().forEach((sku, stat) -> result.put(
                    sku.trim().toUpperCase(Locale.ROOT), stat));
            return result;
        } catch (DataAccessException ignored) {
            // Historical finance rates remain available when no comparable return tables exist.
            return Map.of();
        }
    }

    private Map<String, BigDecimal> loadProductDeliveryFees() {
        Map<String, BigDecimal> map = new HashMap<>();
        try {
            jdbc.query("""
                    select upper(trim(parent_sku)) as parent_sku, avg(delivery_fee) as fee
                      from wm_ads_product_record
                     where current_version = true and delivery_fee is not null and delivery_fee > 0
                     group by upper(trim(parent_sku))
                    """, rs -> {
                String sku = rs.getString("parent_sku");
                if (sku != null && !sku.isBlank()) {
                    map.put(sku, bd(rs.getBigDecimal("fee")));
                }
            });
        } catch (DataAccessException ignored) {
            // Optional fallback table
        }
        return map;
    }

    private LocalDate queryMaxDate(String sql) {
        try {
            Date d = jdbc.queryForObject(sql, Date.class);
            return d == null ? null : d.toLocalDate();
        } catch (DataAccessException ignored) {
            return null;
        }
    }

    static LocalDate resolveFinalPeriodEnd(String reportMonth, String settlementPeriod) {
        YearMonth ym = YearMonth.parse(reportMonth);
        if (settlementPeriod != null && !settlementPeriod.isBlank()) {
            Matcher m = PERIOD_END_MD.matcher(settlementPeriod.trim());
            if (m.find()) {
                int month = Integer.parseInt(m.group(1));
                int day = Integer.parseInt(m.group(2));
                int year = ym.getYear();
                if (ym.getMonthValue() == 12 && month == 1) year++;
                else if (ym.getMonthValue() == 1 && month == 12) year--;
                int maxDay = YearMonth.of(year, month).lengthOfMonth();
                return LocalDate.of(year, month, Math.min(day, maxDay));
            }
        }
        return ym.atEndOfMonth();
    }

    private static String formatPeriod(LocalDate start, LocalDate end) {
        return String.format("%d.%02d-%d.%02d",
                start.getMonthValue(), start.getDayOfMonth(),
                end.getMonthValue(), end.getDayOfMonth());
    }

    private static BigDecimal bd(Object val) {
        if (val == null) return ZERO;
        if (val instanceof BigDecimal b) return b;
        if (val instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try {
            return new BigDecimal(val.toString().trim());
        } catch (Exception ignored) {
            return ZERO;
        }
    }

    private static boolean isZero(BigDecimal v) {
        return v == null || v.abs().compareTo(new BigDecimal("0.000001")) < 0;
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static boolean validRate(BigDecimal value) {
        return value != null && value.signum() >= 0 && value.compareTo(ONE) <= 0;
    }

    private static String feeParent(String value) {
        return value == null || value.isBlank() ? UNASSIGNED_STYLE : value;
    }

    private static LocalDate earlier(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static BigDecimal safeDiv(BigDecimal num, BigDecimal den) {
        if (isZero(den)) return ZERO;
        return num.divide(den, 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal scale2(BigDecimal v) {
        return (v == null ? ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal scale4(BigDecimal v) {
        return (v == null ? ZERO : v).setScale(4, RoundingMode.HALF_UP);
    }

    private record DateRange(LocalDate start, LocalDate end) {
        int days() {
            return Math.toIntExact(ChronoUnit.DAYS.between(start, end) + 1);
        }

        int addDays(Set<LocalDate> covered, LocalDate lower, LocalDate upper) {
            return addNewDays(covered, lower, upper).size();
        }

        List<LocalDate> addNewDays(Set<LocalDate> covered, LocalDate lower, LocalDate upper) {
            LocalDate last = earlier(end, upper);
            List<LocalDate> added = new ArrayList<>();
            for (LocalDate day = later(start, lower); !day.isAfter(last); day = day.plusDays(1)) {
                if (covered.add(day)) {
                    added.add(day);
                }
            }
            return added;
        }
    }

    private record Coverage(Set<LocalDate> dates) {
        static final Coverage EMPTY = new Coverage(Set.of());

        boolean covers(LocalDate day) {
            return dates.contains(day);
        }

        int days() {
            return dates.size();
        }

    }

    private record SourceCutoffs(LocalDate orders, LocalDate ads, LocalDate wfs, LocalDate storage, LocalDate returns) {}

    private record OrderAgg(BigDecimal qty, BigDecimal revUsd, BigDecimal grossCommission, BigDecimal promotedQty,
                            BigDecimal qtyWithoutWfs, BigDecimal revWithoutStorage,
                            BigDecimal revWithoutReturns, BigDecimal qtyWithoutReturns, BigDecimal grossCommWithoutReturns) {
        static final OrderAgg EMPTY = new OrderAgg(ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO);

        OrderAgg plus(OrderAgg other) {
            return new OrderAgg(qty.add(other.qty), revUsd.add(other.revUsd), grossCommission.add(other.grossCommission),
                    promotedQty.add(other.promotedQty), qtyWithoutWfs.add(other.qtyWithoutWfs),
                    revWithoutStorage.add(other.revWithoutStorage),
                    revWithoutReturns.add(other.revWithoutReturns), qtyWithoutReturns.add(other.qtyWithoutReturns),
                    grossCommWithoutReturns.add(other.grossCommWithoutReturns));
        }

        String commissionBasis() {
            if (qty.signum() == 0) return "NO_SALES";
            if (promotedQty.signum() == 0) return "STANDARD_TIER";
            return promotedQty.compareTo(qty) == 0 ? "ITEM_PROMOTION" : "ITEM_PROMOTION_MIX";
        }
    }

    private record LiveOrderData(Map<String, OrderAgg> bySku, Map<LocalDate, Map<String, OrderAgg>> byDayAndSku) {}
    private record LiveAdData(Map<String, BigDecimal> bySku, Map<LocalDate, BigDecimal> byDaySkuSum,
                              Map<LocalDate, BigDecimal> totalByDay, BigDecimal total, int coveredDays) {}
    private record SkuCostResult(BigDecimal purchaseCny, BigDecimal firstLegCny, String costBasis) {}
    private record SkuRateModel(BigDecimal refAmtRate, BigDecimal unitRefRate, BigDecimal wfsUnit,
                                AssumptionCost pa, SkuCalibration sc,
                                BigDecimal returnUnitPrice, BigDecimal effectiveCommRate) {}
    private record AssumptionCost(BigDecimal purchaseCost, BigDecimal firstLeg, BigDecimal deliveryFee,
                                  BigDecimal refundRate, boolean preferManualRefundRate) {}
    private record RefundRates(BigDecimal amount, BigDecimal units, String basis) {}
    private record WfsSkuFee(BigDecimal wfsFeeUsd, BigDecimal reimbUsd, BigDecimal disposalUsd, BigDecimal otherUsd) {
        static final WfsSkuFee ZERO_FEE = new WfsSkuFee(ZERO, ZERO, ZERO, ZERO);
    }
    private record WfsActuals(Map<String, WfsSkuFee> bySku, Map<LocalDate, WfsSkuFee> byDay, Coverage coverage) {}
    private record StorageActuals(Map<String, BigDecimal> bySku, Map<LocalDate, BigDecimal> byDay, Coverage coverage) {}
    private record ReturnSkuAgg(BigDecimal qty, BigDecimal orderAmtSum, BigDecimal orderAmtQty, BigDecimal totalRefundAmt) {
        static final ReturnSkuAgg EMPTY = new ReturnSkuAgg(ZERO, ZERO, ZERO, ZERO);

        ReturnSkuAgg plus(ReturnSkuAgg other) {
            return new ReturnSkuAgg(qty.add(other.qty), orderAmtSum.add(other.orderAmtSum),
                    orderAmtQty.add(other.orderAmtQty), totalRefundAmt.add(other.totalRefundAmt));
        }

        BigDecimal preTaxUsd(BigDecimal fallbackUnitPrice) {
            if (isZero(qty)) return ZERO;
            BigDecimal remainingQty = qty.subtract(orderAmtQty);
            if (remainingQty.signum() <= 0) {
                return orderAmtSum;
            }
            BigDecimal unit = positive(fallbackUnitPrice)
                    ? fallbackUnitPrice
                    : safeDiv(totalRefundAmt, qty.multiply(PRETAX_REFUND_DIVISOR));
            return orderAmtSum.add(remainingQty.multiply(unit));
        }
    }
    private record ReturnActuals(Map<String, ReturnSkuAgg> bySku, Map<LocalDate, Map<String, ReturnSkuAgg>> byDayAndSku,
                                 Coverage coverage) {
        static final ReturnActuals EMPTY = new ReturnActuals(Map.of(), Map.of(), Coverage.EMPTY);
    }

    private static final class StorageWindow {
        final DateRange period;
        final Map<String, BigDecimal> fees = new HashMap<>();
        private Timestamp latestImport;

        StorageWindow(DateRange period) {
            this.period = period;
        }

        void addFee(String sku, BigDecimal fee, Timestamp uploadedAt) {
            fees.merge(sku, fee, BigDecimal::add);
            if (uploadedAt != null && (latestImport == null || uploadedAt.after(latestImport))) {
                latestImport = uploadedAt;
            }
        }

        Timestamp latestImport() {
            return latestImport;
        }
    }

    private static final class SkuAcc {
        int rawQty;
        BigDecimal rawRev = ZERO;
        BigDecimal wQty = ZERO;
        BigDecimal wRev = ZERO;
        BigDecimal wRefQty = ZERO;
        BigDecimal wRefUsd = ZERO;
        BigDecimal wWfsUsd = ZERO;
        BigDecimal wPurCny = ZERO;
        BigDecimal wFlCny = ZERO;
    }

    private record SkuCalibration(
            int qty,
            BigDecimal revUsd,
            BigDecimal refundAmountRate,
            BigDecimal unitRefundRate,
            BigDecimal wfsUnitFeeUsd,
            BigDecimal purchaseUnitCny,
            BigDecimal firstLegUnitCny
    ) {}

    private record Calibration(
            List<String> calibrationMonths,
            BigDecimal defaultExchangeRate,
            BigDecimal storeRefundAmountRate,
            BigDecimal storeUnitRefundRate,
            BigDecimal storeReturnRate,
            BigDecimal storeWfsUnitFeeUsd,
            BigDecimal storeStorageRate,
            BigDecimal storePurchaseRate,
            BigDecimal storeFirstLegRate,
            Map<String, SkuCalibration> bySku,
            Map<String, AssumptionCost> assumptions,
            Map<String, BigDecimal> productDeliveryFees,
            Map<String, RefundRateService.ParentRefundStat> refundStatsBySku,
            Map<String, List<FinanceCommissionRuleService.Rule>> commissionRules,
            Map<String, String> itemsBySku
    ) {}
}
