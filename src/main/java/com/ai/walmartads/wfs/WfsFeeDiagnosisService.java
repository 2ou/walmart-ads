package com.ai.walmartads.wfs;

import com.ai.walmartads.common.WalmartImageUrl;
import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspacePrincipal;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * WFS 配送费诊断服务。
 *
 * <p>基于实测 Walmart WFS 服饰计费阶梯（含 +$0.50 服饰附加费与 +0.25 lb 包装耗材重，
 * 即 ≤ 0.75 lb / 340.2g 才进入 $3.95 档且豁免体积重；售价 &lt; $10 触发 +$1.00 Under$10 附加费），
 * 结合同款同码稳健中位数（自动剔除零重、极端误测与反向幸运低档）对全店在售 SKU 进行自动分桶、
 * 尺码倒挂/同码异色差价识别、在库与窗口期可省金额估算，并提供人工处置跟踪与 Case 申诉导出。</p>
 */
@Service
public class WfsFeeDiagnosisService {

    public static final double DUNNAGE_LB = 0.25;
    public static final double TIER1_CUTOFF_LB = 0.75;
    public static final double GRAMS_PER_LB = 453.59237;
    public static final double TIER1_CUTOFF_G = round1(TIER1_CUTOFF_LB * GRAMS_PER_LB);
    public static final double BORDERLINE_MAX_LB = 0.85;
    public static final double DIM_DIVISOR = 139.0;
    public static final double UNDER_10_SURCHARGE = 1.00;
    private static final double EPS = 1e-6;

    public static final String BUCKET_EXTREME = "EXTREME_OVERMEASURE";
    public static final String BUCKET_ZERO_WT = "ZERO_WEIGHT";
    public static final String BUCKET_DIM_TRAP = "DIM_WEIGHT_TRAP";
    public static final String BUCKET_BORDERLINE = "BORDERLINE_075";
    public static final String BUCKET_UNDER10 = "UNDER_10_SURCHARGE";
    public static final String BUCKET_LUCKY = "LUCKY_LOW_TIER";
    public static final String BUCKET_NORMAL = "NORMAL";
    public static final String BUCKET_MISSING = "MISSING_DATA";

    public static final Set<String> VALID_ACTION_STATUSES = Set.of(
            "PENDING", "WEIGHING", "CASE_OPENED", "REPACK",
            "RETIRE_RELIST", "PROTECTED", "PRICE_ADJUST", "RESOLVED", "IGNORED"
    );

    private static final Map<String, Integer> SIZE_ORDER = Map.ofEntries(
            Map.entry("XXS", 0), Map.entry("XS", 1), Map.entry("S", 2), Map.entry("M", 3),
            Map.entry("L", 4), Map.entry("XL", 5), Map.entry("1X", 5), Map.entry("1XL", 5),
            Map.entry("0X", 4),
            Map.entry("2X", 6), Map.entry("2XL", 6), Map.entry("XXL", 6),
            Map.entry("3X", 7), Map.entry("3XL", 7), Map.entry("XXXL", 7),
            Map.entry("4X", 8), Map.entry("4XL", 8), Map.entry("XXXXL", 8),
            Map.entry("5X", 9), Map.entry("5XL", 9), Map.entry("6X", 10), Map.entry("6XL", 10),
            Map.entry("S-M", 2), Map.entry("M-L", 3), Map.entry("L-XL", 4),
            Map.entry("ONE SIZE", 50), Map.entry("OS", 50)
    );

    private static final Map<String, BucketMeta> BUCKET_META = new LinkedHashMap<>();
    static {
        BUCKET_META.put(BUCKET_EXTREME, new BucketMeta(BUCKET_EXTREME, "P0 极端误测", "极端误测", "P0", 1));
        BUCKET_META.put(BUCKET_ZERO_WT, new BucketMeta(BUCKET_ZERO_WT, "P0 零重异常", "零重异常", "P0", 2));
        BUCKET_META.put(BUCKET_DIM_TRAP, new BucketMeta(BUCKET_DIM_TRAP, "P1 体积重跨档", "体积重跨档", "P1", 3));
        BUCKET_META.put(BUCKET_BORDERLINE, new BucketMeta(BUCKET_BORDERLINE, "P2 卡线 0.75 lb", "卡线压重", "P2", 4));
        BUCKET_META.put(BUCKET_UNDER10, new BucketMeta(BUCKET_UNDER10, "低价附加费", "Under$10", "INFO", 5));
        BUCKET_META.put(BUCKET_LUCKY, new BucketMeta(BUCKET_LUCKY, "幸运低档 · 保护", "幸运保护", "PROTECT", 6));
        BUCKET_META.put(BUCKET_NORMAL, new BucketMeta(BUCKET_NORMAL, "正常计费", "正常", "OK", 7));
        BUCKET_META.put(BUCKET_MISSING, new BucketMeta(BUCKET_MISSING, "缺数据待同步", "缺数据", "NA", 8));
    }

    private final NamedParameterJdbcTemplate jdbc;

    public WfsFeeDiagnosisService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public OverviewResponse overview(int requestedWindowDays, double requestedFxRate, boolean hideClearance) {
        int windowDays = Set.of(30, 60, 90, 180).contains(requestedWindowDays) ? requestedWindowDays : 90;
        double fxRate = requestedFxRate > 1.0 && requestedFxRate < 20.0 ? round4(requestedFxRate) : 7.0;
        double annualFactor = 365.0 / windowDays;

        // 1. Catalog rows
        List<CatalogRow> allCatalog = loadActiveCatalog();
        Map<String, String> lifecycleByParent = loadParentLifecycle();

        int hiddenClearanceSkus = 0;
        List<CatalogRow> catalog = new ArrayList<>(allCatalog.size());
        for (CatalogRow row : allCatalog) {
            String mode = lifecycleByParent.getOrDefault(row.parentSku(), "NORMAL");
            if (hideClearance && "CLEARANCE".equalsIgnoreCase(mode)) {
                hiddenClearanceSkus++;
                continue;
            }
            catalog.add(row.withLifecycle(mode));
        }

        // Build GTIN lookup for fallback matching
        Map<String, String> gtinToSku = new HashMap<>();
        for (CatalogRow row : allCatalog) {
            String g1 = normalizeGtin(row.gtin());
            if (g1 != null) gtinToSku.putIfAbsent(g1, row.sku());
            String g2 = normalizeGtin(row.upc());
            if (g2 != null) gtinToSku.putIfAbsent(g2, row.sku());
        }

        // 2. Storage latest period meta & latest measured dimensions per SKU
        PeriodMeta storagePeriod = loadLatestStoragePeriod();
        Map<String, DimSnapshot> dimBySku = loadLatestDimensions(gtinToSku);

        // 3. Settlement latest period meta & actual unit base fees
        PeriodMeta settlementPeriod = loadLatestSettlementPeriod();
        Map<String, SettlementFeeStat> settlementBySku = loadSettlementFeeStats(gtinToSku, settlementPeriod.end());

        // 4. Order velocity over selected window anchored to max order_date
        LocalDate maxOrderDate = loadMaxOrderDate();
        LocalDate windowStart = maxOrderDate != null ? maxOrderDate.minusDays(windowDays - 1L) : LocalDate.now().minusDays(windowDays - 1L);
        LocalDate start30d = maxOrderDate != null ? maxOrderDate.minusDays(29L) : LocalDate.now().minusDays(29L);
        Map<String, VelocityStat> velocityBySku = loadVelocity(windowStart, start30d);

        // 5. Saved manual actions
        Map<String, ActionRecord> actionsBySku = loadActions();

        // 6. Enrich raw rows (resolve effective fee, Under$10 surcharge, dim weight)
        LocalDate recentCutoff = settlementPeriod.end() != null ? settlementPeriod.end().minusDays(35) : null;
        List<EnrichedSku> enriched = new ArrayList<>(catalog.size());
        for (CatalogRow cat : catalog) {
            DimSnapshot dim = dimBySku.get(cat.sku());
            if (dim == null) {
                dim = dimBySku.get(stripWfsSuffix(cat.sku()));
            }
            SettlementFeeStat settle = settlementBySku.get(cat.sku());
            if (settle == null) {
                settle = settlementBySku.get(stripWfsSuffix(cat.sku()));
            }
            VelocityStat vel = velocityBySku.getOrDefault(cat.sku(), VelocityStat.ZERO);
            ActionRecord action = actionsBySku.get(cat.sku());

            Double effPrice = firstPositive(cat.price(), cat.buyBoxPrice());
            Double catFee = cat.catalogFee() != null && cat.catalogFee() > 0 ? round2(cat.catalogFee()) : null;
            Double recentActualBase = (settle != null && settle.latestBaseFee() != null
                    && recentCutoff != null && settle.latestPeriodEnd() != null
                    && !settle.latestPeriodEnd().isBefore(recentCutoff))
                    ? round2(settle.latestBaseFee()) : null;
            Double histActualBase = settle != null && settle.histBaseFee() != null ? round2(settle.histBaseFee()) : null;

            boolean priceUnder10 = effPrice != null && effPrice < 10.0 - EPS;
            boolean settleUnder10 = settle != null && settle.recentHasUnder10();

            Double effectiveBaseFee = null;
            Double chargedFee = null;
            String feeSource = "MISSING";
            boolean hasUnder10 = false;

            if (recentActualBase != null && recentActualBase > 0) {
                effectiveBaseFee = recentActualBase;
                hasUnder10 = settleUnder10 || priceUnder10;
                chargedFee = settleUnder10 && settle.latestRawFee() != null
                        ? round2(settle.latestRawFee())
                        : (priceUnder10 ? round2(effectiveBaseFee + UNDER_10_SURCHARGE) : effectiveBaseFee);
                feeSource = "SETTLEMENT_LATEST";
            } else if (catFee != null) {
                if (priceUnder10 && looksLikeUnder10CatalogFee(catFee)) {
                    hasUnder10 = true;
                    chargedFee = catFee;
                    effectiveBaseFee = round2(Math.max(0.0, catFee - UNDER_10_SURCHARGE));
                } else if (Math.abs(catFee - 4.95) <= 0.03) {
                    // Apparel WFS has no $4.95 base tier; $4.95 in catalog is a cached $3.95 + $1.00 Under$10 promo fee
                    hasUnder10 = priceUnder10;
                    effectiveBaseFee = 3.95;
                    chargedFee = priceUnder10 ? 4.95 : 3.95;
                } else {
                    hasUnder10 = priceUnder10;
                    effectiveBaseFee = catFee;
                    chargedFee = priceUnder10 ? round2(catFee + UNDER_10_SURCHARGE) : catFee;
                }
                feeSource = "CATALOG";
            } else if (histActualBase != null && histActualBase > 0) {
                effectiveBaseFee = histActualBase;
                hasUnder10 = priceUnder10;
                chargedFee = priceUnder10 ? round2(effectiveBaseFee + UNDER_10_SURCHARGE) : effectiveBaseFee;
                feeSource = "SETTLEMENT_HISTORY";
            }

            Double wtLb = dim != null ? dim.weightLb() : null;
            Double lenIn = dim != null ? dim.lengthIn() : null;
            Double widIn = dim != null ? dim.widthIn() : null;
            Double hgtIn = dim != null ? dim.heightIn() : null;
            Double volCuIn = (lenIn != null && widIn != null && hgtIn != null && lenIn > 0 && widIn > 0 && hgtIn > 0)
                    ? round2(lenIn * widIn * hgtIn) : null;
            Double dimWt139 = volCuIn != null ? round3(volCuIn / DIM_DIVISOR) : null;

            Double billableWt = null;
            Double predictedFee = null;
            Boolean modelMatched = null;
            boolean dimDominates = false;

            if (wtLb != null && wtLb > 0) {
                double d = dimWt139 != null ? dimWt139 : 0.0;
                dimDominates = d > wtLb + EPS;
                if (wtLb <= TIER1_CUTOFF_LB + EPS) {
                    billableWt = round3(wtLb + DUNNAGE_LB);
                    predictedFee = 3.95;
                } else if (wtLb <= 1.00 + EPS) {
                    // Empirical WFS Apparel: unit_wt in (0.75, 1.00] is usually dim-weight exempt ($5.45)
                    billableWt = round3(wtLb + DUNNAGE_LB);
                    predictedFee = apparelFeeForBillWeight(wtLb + DUNNAGE_LB);
                } else {
                    billableWt = round3(Math.max(wtLb, d) + DUNNAGE_LB);
                    predictedFee = apparelFeeForBillWeight(Math.max(wtLb, d) + DUNNAGE_LB);
                }
                if (effectiveBaseFee != null) {
                    modelMatched = Math.abs(predictedFee - effectiveBaseFee) <= 0.02;
                }
            }

            enriched.add(new EnrichedSku(
                    cat, dim, settle, vel, action,
                    effPrice, catFee, recentActualBase, histActualBase,
                    effectiveBaseFee, chargedFee, feeSource, hasUnder10,
                    lenIn, widIn, hgtIn, wtLb, volCuIn, dimWt139,
                    billableWt, dimDominates, predictedFee, modelMatched
            ));
        }

        // 7. Compute robust parent & (parent, size) peer baselines (excluding zero-wt, extreme >= 2.5 lb, lucky under-measured)
        Map<String, List<EnrichedSku>> byParent = enriched.stream()
                .collect(Collectors.groupingBy(e -> e.cat().parentSku(), LinkedHashMap::new, Collectors.toList()));

        Map<String, Double> parentCleanMedWt = new HashMap<>();
        Map<String, Double> parentCleanMedFee = new HashMap<>();
        Map<String, Double> parentCleanMedVol = new HashMap<>();
        Map<String, PeerBench> peerByParentSize = new HashMap<>();

        for (Map.Entry<String, List<EnrichedSku>> entry : byParent.entrySet()) {
            String ps = entry.getKey();
            List<EnrichedSku> rows = entry.getValue();

            List<Double> coarseWts = rows.stream()
                    .map(EnrichedSku::wtLb)
                    .filter(w -> w != null && w > 0.15 && w < 2.60)
                    .sorted()
                    .toList();
            Double rawMedWt = median(coarseWts);
            if (rawMedWt == null) {
                rawMedWt = median(rows.stream().map(EnrichedSku::wtLb).filter(w -> w != null && w > 0.01).sorted().toList());
            }

            final Double fRawMedWt = rawMedWt;
            List<EnrichedSku> cleanParentRows = rows.stream()
                    .filter(r -> r.wtLb() != null && r.wtLb() > 0.15)
                    .filter(r -> !(fRawMedWt != null && fRawMedWt >= 0.72 && r.wtLb() <= 0.45))
                    .filter(r -> r.wtLb() < 2.50 && (fRawMedWt == null || r.wtLb() < Math.max(2.0, fRawMedWt * 2.1)))
                    .toList();
            if (cleanParentRows.isEmpty()) {
                cleanParentRows = rows.stream().filter(r -> r.wtLb() != null && r.wtLb() > 0.01).toList();
            }

            Double pMedWt = median(cleanParentRows.stream().map(EnrichedSku::wtLb).filter(Objects::nonNull).sorted().toList());
            Double pMedFee = median(cleanParentRows.stream().map(EnrichedSku::effectiveBaseFee).filter(Objects::nonNull).sorted().toList());
            if (pMedFee == null) {
                pMedFee = median(rows.stream().map(EnrichedSku::effectiveBaseFee).filter(Objects::nonNull).sorted().toList());
            }
            Double pMedVol = median(cleanParentRows.stream()
                    .map(EnrichedSku::volCuIn)
                    .filter(v -> v != null && v >= 65.0)
                    .sorted()
                    .toList());

            if (pMedWt != null) parentCleanMedWt.put(ps, pMedWt);
            if (pMedFee != null) parentCleanMedFee.put(ps, pMedFee);
            if (pMedVol != null) parentCleanMedVol.put(ps, pMedVol);

            Map<String, List<EnrichedSku>> bySize = rows.stream()
                    .collect(Collectors.groupingBy(r -> normSize(r.cat().size())));
            for (Map.Entry<String, List<EnrichedSku>> szEntry : bySize.entrySet()) {
                String szKey = ps + "|" + szEntry.getKey();
                List<EnrichedSku> szRows = szEntry.getValue();
                List<EnrichedSku> cleanSz = szRows.stream()
                        .filter(r -> r.wtLb() != null && r.wtLb() > 0.15)
                        .filter(r -> !(pMedWt != null && pMedWt >= 0.72 && r.wtLb() <= 0.48))
                        .filter(r -> !(r.volCuIn() != null && r.volCuIn() < 65.0 && r.effectiveBaseFee() == null))
                        .filter(r -> r.wtLb() < 2.50 && (pMedWt == null || r.wtLb() < Math.max(2.0, pMedWt * 2.1)))
                        .toList();

                Double sMedWt = median(cleanSz.stream().map(EnrichedSku::wtLb).filter(Objects::nonNull).sorted().toList());
                Double sMedDim = median(cleanSz.stream().map(EnrichedSku::dimWt139).filter(Objects::nonNull).sorted().toList());
                Double sMedVol = median(cleanSz.stream().map(EnrichedSku::volCuIn).filter(v -> v != null && v >= 65.0).sorted().toList());
                Double sMedFee = median(cleanSz.stream().map(EnrichedSku::effectiveBaseFee).filter(Objects::nonNull).sorted().toList());
                Double sMinNonLuckyFee = cleanSz.stream()
                        .map(EnrichedSku::effectiveBaseFee)
                        .filter(Objects::nonNull)
                        .min(Double::compareTo)
                        .orElse(null);

                Double refWt = sMedWt != null ? sMedWt : pMedWt;
                Double refFee = sMedFee != null ? sMedFee : pMedFee;
                Double refVol = sMedVol != null ? sMedVol : pMedVol;
                Double allMinFee = szRows.stream().map(EnrichedSku::effectiveBaseFee).filter(Objects::nonNull).min(Double::compareTo).orElse(null);
                Double allMaxFee = szRows.stream().map(EnrichedSku::effectiveBaseFee).filter(Objects::nonNull).max(Double::compareTo).orElse(null);
                Double spread = (sMinNonLuckyFee != null && allMaxFee != null)
                        ? round2(Math.max(0.0, allMaxFee - sMinNonLuckyFee))
                        : (allMinFee != null && allMaxFee != null ? round2(allMaxFee - allMinFee) : 0.0);

                peerByParentSize.put(szKey, new PeerBench(
                        refWt, sMedDim, refVol, refFee, sMinNonLuckyFee, szRows.size(), cleanSz.size(), spread
                ));
            }
        }

        // 8. Preliminary lucky set (needed so cross-size inversion ignores lucky low outliers)
        Set<String> luckySkus = new HashSet<>();
        for (EnrichedSku e : enriched) {
            if (isLuckyLowTier(e, parentCleanMedWt.get(e.cat().parentSku()),
                    peerByParentSize.get(e.cat().parentSku() + "|" + normSize(e.cat().size())))) {
                luckySkus.add(e.cat().sku());
            }
        }

        // 9. Detect size inversions within same (parent, color), comparing against non-lucky larger sizes
        Map<String, String> inversionDetailBySku = new HashMap<>();
        Map<String, List<EnrichedSku>> byParentColor = enriched.stream()
                .collect(Collectors.groupingBy(e -> e.cat().parentSku() + "|" + normColor(e.cat().color())));
        for (List<EnrichedSku> group : byParentColor.values()) {
            List<EnrichedSku> ranked = group.stream()
                    .filter(e -> e.effectiveBaseFee() != null && sizeRank(e.cat().size()) < 40)
                    .sorted(Comparator.comparingInt(e -> sizeRank(e.cat().size())))
                    .toList();
            for (int i = 0; i < ranked.size(); i++) {
                EnrichedSku small = ranked.get(i);
                int rSmall = sizeRank(small.cat().size());
                EnrichedSku bestLarger = null;
                double maxDiff = 0.0;
                for (int j = i + 1; j < ranked.size(); j++) {
                    EnrichedSku large = ranked.get(j);
                    if (sizeRank(large.cat().size()) <= rSmall) continue;
                    if (luckySkus.contains(large.cat().sku())) continue;
                    double diff = small.effectiveBaseFee() - large.effectiveBaseFee();
                    if (diff >= 0.40 - EPS && diff > maxDiff) {
                        maxDiff = diff;
                        bestLarger = large;
                    }
                }
                if (bestLarger != null) {
                    inversionDetailBySku.put(small.cat().sku(), String.format(Locale.US,
                            "%s 码收 $%.2f，反比同色 %s 码 ($%.2f) 贵 $%.2f",
                            displayOrDash(small.cat().size()), small.effectiveBaseFee(),
                            displayOrDash(bestLarger.cat().size()), bestLarger.effectiveBaseFee(), maxDiff));
                }
            }
        }

        // 10. Classify each SKU into its diagnostic bucket
        List<SkuDiagnosisRow> skuRows = new ArrayList<>(enriched.size());
        int dimCovered = 0;
        int feeCovered = 0;
        int modelEvaluated = 0;
        int modelMatched = 0;
        Set<String> spreadGroups = new HashSet<>();

        for (EnrichedSku e : enriched) {
            CatalogRow cat = e.cat();
            String ps = cat.parentSku();
            String szNorm = normSize(cat.size());
            PeerBench peer = peerByParentSize.get(ps + "|" + szNorm);
            Double pMedWt = parentCleanMedWt.get(ps);
            Double pMedFee = parentCleanMedFee.get(ps);

            if (e.wtLb() != null) dimCovered++;
            if (e.effectiveBaseFee() != null) feeCovered++;
            if (e.modelMatched() != null) {
                modelEvaluated++;
                if (e.modelMatched()) modelMatched++;
            }

            Double peerWt = peer != null ? peer.medianWtLb() : pMedWt;
            Double peerFee = peer != null && peer.medianFee() != null ? peer.medianFee() : pMedFee;
            Double expectedPeerFee = peerWt != null
                    ? (peerWt <= TIER1_CUTOFF_LB + EPS ? 3.95 : apparelFeeForBillWeight(peerWt + DUNNAGE_LB))
                    : peerFee;
            Double peerVol = peer != null ? peer.medianVolCuIn() : parentCleanMedVol.get(ps);
            Double volMultiplier = (e.volCuIn() != null && peerVol != null && peerVol > 1.0)
                    ? round2(e.volCuIn() / peerVol) : null;

            String bucket;
            Double targetFee = e.effectiveBaseFee();
            double savingPerUnit = 0.0;
            double protectedPerUnit = 0.0;
            Double overCutoffGrams = null;
            String reason;
            String recAction;
            String recActionLabel;

            Double wt = e.wtLb();
            Double dimWt = e.dimWt139();
            Double fee = e.effectiveBaseFee();
            Double charged = e.chargedFee();
            boolean hasStorage = e.dim() != null;

            if (fee == null || (!hasStorage && wt == null)) {
                bucket = BUCKET_MISSING;
                targetFee = expectedPeerFee;
                reason = fee == null && wt == null
                        ? "缺少实测尺寸重量与配送费记录（多为未入库或未出账新 SKU）"
                        : (wt == null ? "已有配送费，但缺少 Storage 实测长宽高重" : "已有 Storage 尺寸记录，但缺少配送费数据");
                recAction = "SYNC_DATA";
                recActionLabel = "待导入/入库同步";
            } else if (wt == null || wt <= 0.0001) {
                bucket = BUCKET_ZERO_WT;
                targetFee = expectedPeerFee != null ? expectedPeerFee : 3.95;
                savingPerUnit = round2(Math.max(0.0, fee - targetFee));
                reason = String.format(Locale.US, "Storage 报表实测重量为 0 lb，但按 $%.2f 扣费，属于重量属性缺失/异常", fee);
                recAction = "CASE_DISPUTE";
                recActionLabel = "核查重量 + 申诉复测";
            } else if (isExtremeOvermeasure(wt, dimWt, fee, peerWt, expectedPeerFee)) {
                bucket = BUCKET_EXTREME;
                targetFee = expectedPeerFee != null ? Math.min(fee, expectedPeerFee) : 5.45;
                savingPerUnit = round2(Math.max(0.0, fee - targetFee));
                if (dimWt != null && dimWt > wt * 1.4 && dimWt >= 3.5) {
                    reason = String.format(Locale.US,
                            "疑似整箱/叠件或高度误扫：实重 %.2f lb，尺寸 %.1f×%.1f×%.1f in（体积重 %.2f lb），收 $%.2f（同款基准约 $%.2f）",
                            wt, nz(e.lenIn()), nz(e.widIn()), nz(e.hgtIn()), dimWt, fee, targetFee);
                } else {
                    reason = String.format(Locale.US,
                            "疑似整箱/叠件称重：实测 %.2f lb（同款同码基准 %.2f lb），收 $%.2f（基准 $%.2f）",
                            wt, peerWt != null ? peerWt : wt, fee, targetFee);
                }
                recAction = "CASE_DISPUTE";
                recActionLabel = "立刻开 Case 重测 + 追赔";
            } else if (e.hasUnder10Surcharge() && e.effPrice() != null && e.effPrice() < 10.0 - EPS) {
                bucket = BUCKET_UNDER10;
                targetFee = fee; // removing $1 surcharge brings chargedFee back to baseFee
                savingPerUnit = charged != null ? round2(Math.max(0.0, charged - fee)) : UNDER_10_SURCHARGE;
                reason = String.format(Locale.US,
                        "当前售价 $%.2f < $10.00，触发 Walmart Under$10 低价附加费 +$1.00（基础档 $%.2f → 实扣 $%.2f），非仓库误测",
                        e.effPrice(), fee, charged != null ? charged : fee + 1.0);
                recAction = "RAISE_PRICE";
                recActionLabel = "提价至 ≥ $10.00";
            } else if (isDimWeightTrap(wt, dimWt, fee)) {
                bucket = BUCKET_DIM_TRAP;
                targetFee = wt <= TIER1_CUTOFF_LB + EPS ? 3.95 : apparelFeeForBillWeight(wt + DUNNAGE_LB);
                savingPerUnit = round2(Math.max(0.0, fee - targetFee));
                reason = String.format(Locale.US,
                        "实重 %.2f lb（含耗材 %.2f lb 仅属 $%.2f 档），但包装鼓包 %.1f×%.1f×%.1f in（体积重 %.2f lb）抬升至 $%.2f",
                        wt, wt + DUNNAGE_LB, targetFee, nz(e.lenIn()), nz(e.widIn()), nz(e.hgtIn()),
                        dimWt != null ? dimWt : 0.0, fee);
                recAction = "REPACK_OR_RETEST";
                recActionLabel = "紧压/抽气包装或复测";
            } else if (wt > TIER1_CUTOFF_LB + EPS && wt <= BORDERLINE_MAX_LB + EPS && fee >= 5.44) {
                bucket = BUCKET_BORDERLINE;
                targetFee = 3.95;
                savingPerUnit = round2(Math.max(0.0, fee - 3.95));
                overCutoffGrams = round1((wt - TIER1_CUTOFF_LB) * GRAMS_PER_LB);
                reason = String.format(Locale.US,
                        "实测 %.2f lb (%.0fg)，仅超 0.75 lb (340g) 门槛 +%.1fg，跨档多付 $%.2f/单",
                        wt, wt * GRAMS_PER_LB, overCutoffGrams, savingPerUnit);
                recAction = overCutoffGrams <= 18.5 ? "WEIGH_AND_THIN_BAG" : "WEIGH_VERIFY";
                recActionLabel = overCutoffGrams <= 18.5 ? "高概率压进 · 换薄袋/复测" : "电子秤实称核查";
            } else if (luckySkus.contains(cat.sku())) {
                bucket = BUCKET_LUCKY;
                double benchFee = expectedPeerFee != null && expectedPeerFee > fee ? expectedPeerFee : 5.45;
                targetFee = fee;
                protectedPerUnit = round2(Math.max(0.0, benchFee - fee));
                reason = wt > TIER1_CUTOFF_LB + EPS
                        ? String.format(Locale.US, "反向优惠：实重 %.2f lb 仍按 $%.2f 结算，每单反省 $%.2f，严禁重测/重上", wt, fee, protectedPerUnit)
                        : String.format(Locale.US, "反向低测：实测仅 %.2f lb（同款基准 %.2f lb），享 $%.2f 低档，每单反省 $%.2f，严禁重测/重上",
                        wt, peerWt != null ? peerWt : (pMedWt != null ? pMedWt : 0.9), fee, protectedPerUnit);
                recAction = "PROTECT_LOCK";
                recActionLabel = "锁定保护 · 严禁动它";
            } else {
                bucket = BUCKET_NORMAL;
                targetFee = fee;
                reason = String.format(Locale.US, "计费与 WFS 阶梯一致（实重 %.2f lb + 0.25 lb 耗材 = %.2f lb）",
                        wt, wt + DUNNAGE_LB);
                recAction = "KEEP";
                recActionLabel = "保持现状";
            }

            // Cross-color spread within same (parent, size) ignoring lucky outliers
            boolean sameSizeSpreadFlag = false;
            if (peer != null && peer.minNonLuckyFee() != null && fee != null
                    && !luckySkus.contains(cat.sku())
                    && fee - peer.minNonLuckyFee() >= 0.30 - EPS) {
                sameSizeSpreadFlag = true;
                spreadGroups.add(ps + "|" + szNorm);
            }

            String invDetail = inversionDetailBySku.get(cat.sku());
            boolean sizeInversionFlag = invDetail != null;

            // Smart "retire / relist candidate" indicator:
            // Only suggest as candidate when actionable overpay AND low stock (<=5) AND low reviews (<=5),
            // so high-review/high-stock SKUs default to dispute/repack instead of losing ranking!
            boolean actionableBucket = BUCKET_EXTREME.equals(bucket) || BUCKET_DIM_TRAP.equals(bucket)
                    || BUCKET_BORDERLINE.equals(bucket) || BUCKET_ZERO_WT.equals(bucket);
            int wfsAvail = cat.wfsAvailable();
            int reviews = cat.reviewCount();
            boolean retireRelistCandidate = actionableBucket && savingPerUnit >= 0.49
                    && wfsAvail <= 5 && reviews <= 5;

            int soldWin = e.vel().soldWindow();
            double overpayWin = round2(savingPerUnit * soldWin);
            double invSave = round2(savingPerUnit * wfsAvail);
            double protWin = round2(protectedPerUnit * soldWin);
            double protInv = round2(protectedPerUnit * wfsAvail);

            Double feeRatioPct = (fee != null && e.effPrice() != null && e.effPrice() > 0)
                    ? round1(fee / e.effPrice() * 100.0) : null;
            Double chargedFeeRatioPct = (charged != null && e.effPrice() != null && e.effPrice() > 0)
                    ? round1(charged / e.effPrice() * 100.0) : null;

            ActionRecord act = e.action();
            String actionStatus = act != null ? act.actionStatus()
                    : (BUCKET_LUCKY.equals(bucket) ? "PROTECTED" : "PENDING");
            Double actualWeightG = act != null ? act.actualWeightG() : null;
            Boolean actualWeightFitsTier1 = actualWeightG != null ? (actualWeightG <= TIER1_CUTOFF_LB * GRAMS_PER_LB + 0.05) : null;

            BucketMeta bm = BUCKET_META.get(bucket);
            skuRows.add(new SkuDiagnosisRow(
                    cat.sku(), ps, cat.itemId(), cat.gtin(),
                    displayOrDash(cat.color()), displayOrDash(cat.size()), sizeRank(cat.size()),
                    WalmartImageUrl.thumb(cat.mainImageUrl()), cat.itemUrl(), cat.productName(),
                    cat.listingStatus(), cat.replenishmentMode(),
                    cat.price(), cat.buyBoxPrice(), e.effPrice(), cat.purchaseCost(),
                    reviews, cat.averageRating(), wfsAvail, soldWin, e.vel().sold30d(), round2(e.vel().revenueWindow()),
                    fee, charged, e.catFee(), e.recentActualBase(), e.histActualBase(),
                    e.feeSource(), e.hasUnder10Surcharge(), e.predictedFee(), e.modelMatched(),
                    feeRatioPct, chargedFeeRatioPct,
                    e.lenIn(), e.widIn(), e.hgtIn(), wt,
                    wt != null ? round1(wt * GRAMS_PER_LB) : null,
                    e.volCuIn(), dimWt, e.billableWt(), e.dimDominates(),
                    e.dim() != null ? e.dim().periodEnd() : null,
                    e.dim() != null ? e.dim().sourceFile() : null,
                    e.dim() != null ? e.dim().stdDailyFee() : null,
                    volMultiplier,
                    peer != null ? peer.medianFee() : null,
                    peer != null ? peer.medianWtLb() : null,
                    peer != null ? peer.medianDimWt() : null,
                    peer != null ? peer.minNonLuckyFee() : null,
                    peer != null ? peer.totalCount() : 0,
                    peer != null ? peer.colorSpread() : 0.0,
                    pMedWt, pMedFee,
                    bucket, bm.label(), bm.priority(),
                    targetFee, savingPerUnit, overpayWin, invSave,
                    protectedPerUnit, protWin, protInv, overCutoffGrams,
                    reason, recAction, recActionLabel, retireRelistCandidate,
                    sameSizeSpreadFlag, sizeInversionFlag, invDetail,
                    actionStatus,
                    act != null ? act.caseId() : null,
                    actualWeightG, actualWeightFitsTier1,
                    act != null ? act.reimbursedUsd() : null,
                    act != null ? act.note() : null,
                    act != null ? act.updatedBy() : null,
                    act != null ? act.updatedAt() : null,
                    act != null
            ));
        }

        // Default sort: bucket severity -> (overpayWindowUsd + invSavingsUsd) desc -> sold desc
        skuRows.sort(Comparator
                .comparingInt((SkuDiagnosisRow r) -> BUCKET_META.get(r.bucket()).order())
                .thenComparing(Comparator.comparingDouble((SkuDiagnosisRow r) -> r.overpayWindowUsd() + r.invSavingsUsd() + r.protectedWindowUsd()).reversed())
                .thenComparing(Comparator.comparingInt(SkuDiagnosisRow::soldWindow).reversed())
                .thenComparing(SkuDiagnosisRow::sku));

        // 11. Build summary & bucket breakdown & tier distribution
        Summary summary = buildSummary(skuRows, spreadGroups.size(), annualFactor, fxRate);

        // 12. Build style rollups (for style selector + color×size matrix)
        List<StyleRollup> styles = buildStyleRollups(skuRows);

        Meta meta = new Meta(
                windowDays, fxRate, hideClearance,
                windowStart, maxOrderDate,
                storagePeriod.start(), storagePeriod.end(), storagePeriod.skuCount(),
                settlementPeriod.start(), settlementPeriod.end(), settlementPeriod.skuCount(),
                allCatalog.size(), hiddenClearanceSkus, skuRows.size(), styles.size(),
                dimCovered, skuRows.isEmpty() ? 0.0 : round1(dimCovered * 100.0 / skuRows.size()),
                feeCovered, skuRows.isEmpty() ? 0.0 : round1(feeCovered * 100.0 / skuRows.size()),
                modelMatched, modelEvaluated, modelEvaluated == 0 ? 0.0 : round1(modelMatched * 100.0 / modelEvaluated),
                DUNNAGE_LB, TIER1_CUTOFF_LB, TIER1_CUTOFF_G, DIM_DIVISOR,
                LocalDateTime.now().toString()
        );

        return new OverviewResponse(meta, summary, styles, skuRows);
    }

    public SkuHistoryResponse skuHistory(String rawSku) {
        String sku = normalizeSku(rawSku);
        if (sku == null) throw new IllegalArgumentException("SKU 不能为空");
        String bare = stripWfsSuffix(sku);

        List<Map<String, Object>> catList = jdbc.queryForList("""
                SELECT sku, parent_sku, product_id, gtin, upc, color, size, price, delivery_fee, product_name
                  FROM wm_ads_product_record
                 WHERE current_version = 1 AND UPPER(TRIM(sku)) IN (:sku, :bare)
                 LIMIT 1
                """, new MapSqlParameterSource().addValue("sku", sku).addValue("bare", bare));
        Map<String, Object> cat = catList.isEmpty() ? Map.of() : catList.getFirst();
        String gtin = normalizeGtin(str(cat.get("gtin")));
        if (gtin == null) gtin = normalizeGtin(str(cat.get("upc")));
        String parentSku = str(cat.get("parent_sku"));
        String size = str(cat.get("size"));

        List<StorageHistoryRow> storageHistory = jdbc.query("""
                SELECT period_start, period_end, length_in, width_in, height_in, weight_lb,
                       std_daily_fee, final_storage_fee, std_avg_units, source_file
                  FROM wm_ads_wfs_storage_fee
                 WHERE UPPER(TRIM(sku)) IN (:sku, :bare)
                    OR (:gtin IS NOT NULL AND REGEXP_REPLACE(COALESCE(gtin, ''), '^0+', '') = :gtin)
                 ORDER BY period_end DESC, id DESC
                 LIMIT 24
                """, new MapSqlParameterSource()
                        .addValue("sku", sku)
                        .addValue("bare", bare)
                        .addValue("gtin", gtin),
                (rs, rowNum) -> {
                    Double l = dbl(rs.getObject("length_in"));
                    Double w = dbl(rs.getObject("width_in"));
                    Double h = dbl(rs.getObject("height_in"));
                    Double wt = dbl(rs.getObject("weight_lb"));
                    Double vol = (l != null && w != null && h != null && l > 0 && w > 0 && h > 0) ? round2(l * w * h) : null;
                    Double dimWt = vol != null ? round3(vol / DIM_DIVISOR) : null;
                    return new StorageHistoryRow(
                            localDate(rs.getObject("period_start")),
                            localDate(rs.getObject("period_end")),
                            l, w, h, wt, vol, dimWt,
                            dbl(rs.getObject("std_daily_fee")),
                            dbl(rs.getObject("final_storage_fee")),
                            dbl(rs.getObject("std_avg_units")),
                            rs.getString("source_file")
                    );
                });

        List<SettlementHistoryRow> settlementHistory = jdbc.query("""
                SELECT period_start, period_end,
                       CASE WHEN LOWER(COALESCE(detail, '')) LIKE '%under%' THEN 1 ELSE 0 END AS is_u10,
                       COUNT(*) AS txn_cnt,
                       COALESCE(SUM(qty), 0) AS total_qty,
                       AVG(COALESCE(NULLIF(original_amount, 0), net_payable) / NULLIF(qty, 0)) AS avg_unit_fee,
                       MIN(COALESCE(NULLIF(original_amount, 0), net_payable) / NULLIF(qty, 0)) AS min_unit_fee,
                       MAX(COALESCE(NULLIF(original_amount, 0), net_payable) / NULLIF(qty, 0)) AS max_unit_fee
                  FROM wm_ads_wfs_fulfillment_fee
                 WHERE transaction_type = 'FulfillmentFee' AND qty > 0
                   AND (UPPER(TRIM(sku)) IN (:sku, :bare)
                        OR (:gtin IS NOT NULL AND REGEXP_REPLACE(COALESCE(partner_gtin, ''), '^0+', '') = :gtin))
                 GROUP BY period_start, period_end, is_u10
                 ORDER BY period_end DESC, is_u10 ASC
                 LIMIT 24
                """, new MapSqlParameterSource()
                        .addValue("sku", sku)
                        .addValue("bare", bare)
                        .addValue("gtin", gtin),
                (rs, rowNum) -> new SettlementHistoryRow(
                        localDate(rs.getObject("period_start")),
                        localDate(rs.getObject("period_end")),
                        rs.getInt("is_u10") == 1,
                        rs.getInt("txn_cnt"),
                        rs.getInt("total_qty"),
                        round2Obj(dbl(rs.getObject("avg_unit_fee"))),
                        round2Obj(dbl(rs.getObject("min_unit_fee"))),
                        round2Obj(dbl(rs.getObject("max_unit_fee")))
                ));

        // Sample sibling evidence (same parent + size with lower reasonable weight)
        List<Map<String, Object>> siblings = List.of();
        if (parentSku != null && !parentSku.isBlank()) {
            siblings = jdbc.queryForList("""
                    WITH latest_dim AS (
                        SELECT UPPER(TRIM(sku)) AS sku, length_in, width_in, height_in, weight_lb,
                               ROW_NUMBER() OVER (PARTITION BY UPPER(TRIM(sku)) ORDER BY period_end DESC, id DESC) AS rn
                          FROM wm_ads_wfs_storage_fee
                         WHERE weight_lb IS NOT NULL AND weight_lb > 0.45
                    )
                    SELECT p.sku, p.product_id AS item_id, p.color, p.size, p.delivery_fee,
                           d.length_in, d.width_in, d.height_in, d.weight_lb
                      FROM wm_ads_product_record p
                      JOIN latest_dim d ON d.sku = UPPER(TRIM(p.sku)) AND d.rn = 1
                     WHERE p.current_version = 1
                       AND UPPER(TRIM(p.parent_sku)) = UPPER(TRIM(:parentSku))
                       AND UPPER(TRIM(p.sku)) <> :sku
                       AND (:size IS NULL OR UPPER(TRIM(p.size)) = UPPER(TRIM(:size)))
                     ORDER BY d.weight_lb ASC
                     LIMIT 3
                    """, new MapSqlParameterSource()
                    .addValue("parentSku", parentSku)
                    .addValue("sku", sku)
                    .addValue("size", size));
        }

        String caseTemplate = buildEnglishCaseTemplate(sku, cat, storageHistory, siblings);
        return new SkuHistoryResponse(sku, storageHistory, settlementHistory, caseTemplate);
    }

    @Transactional
    public ActionRecord upsertAction(ActionUpsertRequest req) {
        if (req == null) throw new IllegalArgumentException("请求体不能为空");
        String sku = normalizeSku(req.sku());
        if (sku == null) throw new IllegalArgumentException("SKU 不能为空");
        String status = normalizeStatus(req.actionStatus());
        String parentSku = req.parentSku() != null && !req.parentSku().isBlank()
                ? truncate(req.parentSku().strip().toUpperCase(Locale.ROOT), 80) : deriveParentSku(sku);
        String caseId = trimToNull(req.caseId(), 120);
        BigDecimal actualWeightG = req.actualWeightG() != null
                ? BigDecimal.valueOf(req.actualWeightG()).setScale(2, RoundingMode.HALF_UP) : null;
        if (actualWeightG != null && actualWeightG.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("实称克重不能为负数");
        }
        BigDecimal reimbursedUsd = req.reimbursedUsd() != null
                ? BigDecimal.valueOf(req.reimbursedUsd()).setScale(2, RoundingMode.HALF_UP) : null;
        if (reimbursedUsd != null && reimbursedUsd.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("追赔金额不能为负数");
        }
        String note = trimToNull(req.note(), 2000);
        String actor = currentActor();

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("sku", sku)
                .addValue("parentSku", parentSku)
                .addValue("status", status)
                .addValue("caseId", caseId)
                .addValue("actualWeightG", actualWeightG)
                .addValue("reimbursedUsd", reimbursedUsd)
                .addValue("note", note)
                .addValue("actor", actor);

        jdbc.update("""
                INSERT INTO wm_ads_wfs_fee_diagnosis_action
                (sku, parent_sku, action_status, case_id, actual_weight_g, reimbursed_usd, note, updated_by)
                VALUES (:sku, :parentSku, :status, :caseId, :actualWeightG, :reimbursedUsd, :note, :actor)
                ON DUPLICATE KEY UPDATE
                    parent_sku = COALESCE(VALUES(parent_sku), parent_sku),
                    action_status = VALUES(action_status),
                    case_id = VALUES(case_id),
                    actual_weight_g = VALUES(actual_weight_g),
                    reimbursed_usd = VALUES(reimbursed_usd),
                    note = VALUES(note),
                    updated_by = VALUES(updated_by),
                    updated_at = CURRENT_TIMESTAMP(6)
                """, params);

        return new ActionRecord(
                sku, parentSku, status, caseId,
                actualWeightG == null ? null : actualWeightG.doubleValue(),
                reimbursedUsd == null ? null : reimbursedUsd.doubleValue(),
                note, actor, LocalDateTime.now().toString()
        );
    }

    @Transactional
    public int batchUpdateStatus(BatchActionRequest req) {
        if (req == null || req.skus() == null || req.skus().isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个 SKU");
        }
        String status = normalizeStatus(req.actionStatus());
        String note = trimToNull(req.note(), 2000);
        String actor = currentActor();
        int updated = 0;
        for (String rawSku : req.skus()) {
            String sku = normalizeSku(rawSku);
            if (sku == null) continue;
            MapSqlParameterSource params = new MapSqlParameterSource()
                    .addValue("sku", sku)
                    .addValue("parentSku", deriveParentSku(sku))
                    .addValue("status", status)
                    .addValue("note", note)
                    .addValue("actor", actor);
            jdbc.update("""
                    INSERT INTO wm_ads_wfs_fee_diagnosis_action
                    (sku, parent_sku, action_status, note, updated_by)
                    VALUES (:sku, :parentSku, :status, :note, :actor)
                    ON DUPLICATE KEY UPDATE
                        action_status = VALUES(action_status),
                        note = COALESCE(VALUES(note), note),
                        updated_by = VALUES(updated_by),
                        updated_at = CURRENT_TIMESTAMP(6)
                    """, params);
            updated++;
        }
        return updated;
    }

    public byte[] exportWorkbook(int windowDays, double fxRate, boolean hideClearance, String bucketFilter, String parentSkuFilter) throws IOException {
        OverviewResponse data = overview(windowDays, fxRate, hideClearance);
        List<SkuDiagnosisRow> all = data.skus();
        if (parentSkuFilter != null && !parentSkuFilter.isBlank()) {
            String p = parentSkuFilter.strip().toUpperCase(Locale.ROOT);
            all = all.stream().filter(r -> p.equalsIgnoreCase(r.parentSku())).toList();
        }
        List<SkuDiagnosisRow> filtered = all;
        if (bucketFilter != null && !bucketFilter.isBlank() && !"ALL".equalsIgnoreCase(bucketFilter)) {
            String b = bucketFilter.strip().toUpperCase(Locale.ROOT);
            filtered = "ACTIONABLE".equals(b)
                    ? all.stream().filter(r -> Set.of(BUCKET_EXTREME, BUCKET_ZERO_WT, BUCKET_DIM_TRAP, BUCKET_BORDERLINE).contains(r.bucket())).toList()
                    : all.stream().filter(r -> b.equalsIgnoreCase(r.bucket())).toList();
        }

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ExportStyles styles = new ExportStyles(wb);

            writeSummarySheet(wb.createSheet("诊断总览"), data, styles);
            writeSkuSheet(wb.createSheet("P0极端误测-开Case"),
                    all.stream().filter(r -> BUCKET_EXTREME.equals(r.bucket()) || BUCKET_ZERO_WT.equals(r.bucket())).toList(),
                    data.meta().windowDays(), styles, true);
            writeSkuSheet(wb.createSheet("P1体积重跨档-改包装"),
                    all.stream().filter(r -> BUCKET_DIM_TRAP.equals(r.bucket())).toList(),
                    data.meta().windowDays(), styles, false);
            writeSkuSheet(wb.createSheet("P2卡线0.75lb-待实称"),
                    all.stream().filter(r -> BUCKET_BORDERLINE.equals(r.bucket())).toList(),
                    data.meta().windowDays(), styles, false);
            writeSkuSheet(wb.createSheet("幸运低档-严禁重测"),
                    all.stream().filter(r -> BUCKET_LUCKY.equals(r.bucket())).toList(),
                    data.meta().windowDays(), styles, false);
            writeSkuSheet(wb.createSheet("SKU明细清单"), filtered, data.meta().windowDays(), styles, false);

            wb.write(out);
            return out.toByteArray();
        }
    }

    // ---------- Scoring & Classification Helpers ----------

    static double apparelFeeForBillWeight(double billLbWithDunnage) {
        if (billLbWithDunnage <= 1.00 + EPS) return 3.95;
        if (billLbWithDunnage <= 2.00 + EPS) return 5.45;
        if (billLbWithDunnage <= 3.00 + EPS) return 5.95;
        if (billLbWithDunnage <= 4.00 + EPS) return 6.25;
        int ceilLb = (int) Math.ceil(billLbWithDunnage - EPS);
        return round2(6.25 + (ceilLb - 4) * 0.40);
    }

    private static boolean looksLikeUnder10CatalogFee(double fee) {
        return Math.abs(fee - 4.95) <= 0.03
                || Math.abs(fee - 6.45) <= 0.03
                || Math.abs(fee - 6.95) <= 0.03
                || Math.abs(fee - 7.25) <= 0.03;
    }

    private static boolean isExtremeOvermeasure(double wt, Double dimWt, double fee, Double peerWt, Double expectedPeerFee) {
        double d = dimWt != null ? dimWt : 0.0;
        double refFee = expectedPeerFee != null ? expectedPeerFee : 5.45;
        if (fee >= 6.24 && (wt >= 2.20 || d >= 3.50 || (fee - refFee >= 0.79 && (peerWt == null || peerWt <= 1.75)))) {
            return true;
        }
        if (fee - refFee >= 1.49 && (wt >= 1.75 || d >= 2.75)) {
            return true;
        }
        return peerWt != null && peerWt > 0.25 && wt >= Math.max(2.60, peerWt * 2.5) && fee >= 5.94;
    }

    private static boolean isDimWeightTrap(double wt, Double dimWt, double fee) {
        if (wt <= TIER1_CUTOFF_LB + EPS) return false;
        double wtOnlyFee = apparelFeeForBillWeight(wt + DUNNAGE_LB);
        if (fee - wtOnlyFee < 0.29) return false;
        return (dimWt != null && dimWt > wt + 0.05) || fee >= wtOnlyFee + 0.45;
    }

    private static boolean isLuckyLowTier(EnrichedSku e, Double parentMedWt, PeerBench peer) {
        Double fee = e.effectiveBaseFee();
        Double wt = e.wtLb();
        if (fee == null || wt == null || wt <= 0.0001 || fee > 3.96) return false;
        if (wt <= 0.15) return true; // Physically implausible (<68g) placeholder/under-measurement for adult apparel
        if (wt > TIER1_CUTOFF_LB + EPS) return true; // Over 0.75 lb yet still charged $3.95
        if (parentMedWt != null && parentMedWt >= 0.72 && wt <= 0.48) return true;
        Double peerWt = peer != null ? peer.medianWtLb() : null;
        if (peerWt != null && peerWt >= 0.80 && wt < peerWt * 0.65) return true;
        return false;
    }

    private static Summary buildSummary(List<SkuDiagnosisRow> rows, int spreadGroupCount, double annualFactor, double fxRate) {
        Map<String, List<SkuDiagnosisRow>> grouped = rows.stream()
                .collect(Collectors.groupingBy(SkuDiagnosisRow::bucket));

        List<BucketSummary> breakdown = new ArrayList<>();
        for (BucketMeta bm : BUCKET_META.values()) {
            List<SkuDiagnosisRow> list = grouped.getOrDefault(bm.key(), List.of());
            int styleCount = (int) list.stream().map(SkuDiagnosisRow::parentSku).distinct().count();
            int sold = list.stream().mapToInt(SkuDiagnosisRow::soldWindow).sum();
            int wfs = list.stream().mapToInt(SkuDiagnosisRow::wfsAvail).sum();
            boolean isLucky = BUCKET_LUCKY.equals(bm.key());
            double winUsd = round2(list.stream().mapToDouble(r -> isLucky ? r.protectedWindowUsd() : r.overpayWindowUsd()).sum());
            double invUsd = round2(list.stream().mapToDouble(r -> isLucky ? r.protectedInvUsd() : r.invSavingsUsd()).sum());
            double annCny = round0(winUsd * annualFactor * fxRate);
            breakdown.add(new BucketSummary(
                    bm.key(), bm.label(), bm.shortLabel(), bm.priority(),
                    list.size(), styleCount, sold, wfs, winUsd, invUsd, annCny
            ));
        }

        List<SkuDiagnosisRow> p0Ext = grouped.getOrDefault(BUCKET_EXTREME, List.of());
        List<SkuDiagnosisRow> p0Zero = grouped.getOrDefault(BUCKET_ZERO_WT, List.of());
        List<SkuDiagnosisRow> p1 = grouped.getOrDefault(BUCKET_DIM_TRAP, List.of());
        List<SkuDiagnosisRow> p2 = grouped.getOrDefault(BUCKET_BORDERLINE, List.of());
        List<SkuDiagnosisRow> u10 = grouped.getOrDefault(BUCKET_UNDER10, List.of());
        List<SkuDiagnosisRow> lucky = grouped.getOrDefault(BUCKET_LUCKY, List.of());
        List<SkuDiagnosisRow> normal = grouped.getOrDefault(BUCKET_NORMAL, List.of());
        List<SkuDiagnosisRow> missing = grouped.getOrDefault(BUCKET_MISSING, List.of());

        double p0Win = round2(sumOverpayWin(p0Ext) + sumOverpayWin(p0Zero));
        double p0Inv = round2(sumInvSave(p0Ext) + sumInvSave(p0Zero));
        double p1Win = round2(sumOverpayWin(p1));
        double p1Inv = round2(sumInvSave(p1));
        double p2Win = round2(sumOverpayWin(p2));
        double p2Inv = round2(sumInvSave(p2));
        double certainWin = round2(p0Win + p1Win);
        double certainInv = round2(p0Inv + p1Inv);
        double totalWin = round2(certainWin + p2Win);
        double totalInv = round2(certainInv + p2Inv);
        double luckyWin = round2(lucky.stream().mapToDouble(SkuDiagnosisRow::protectedWindowUsd).sum());
        double luckyInv = round2(lucky.stream().mapToDouble(SkuDiagnosisRow::protectedInvUsd).sum());

        double reimbursedTotal = round2(rows.stream()
                .map(SkuDiagnosisRow::reimbursedUsd)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .sum());
        int trackedCount = (int) rows.stream().filter(SkuDiagnosisRow::hasSavedAction).count();
        int caseOpenedCount = (int) rows.stream().filter(r -> "CASE_OPENED".equals(r.actionStatus())).count();
        int retireRelistCount = (int) rows.stream().filter(r -> r.retireRelistCandidate() || "RETIRE_RELIST".equals(r.actionStatus())).count();
        int inversionCount = (int) rows.stream().filter(SkuDiagnosisRow::sizeInversionFlag).count();

        Map<Double, List<SkuDiagnosisRow>> byTier = rows.stream()
                .filter(r -> r.effectiveBaseFee() != null)
                .collect(Collectors.groupingBy(r -> round2(r.effectiveBaseFee())));
        List<TierStat> tierDistribution = byTier.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(en -> new TierStat(
                        en.getKey(),
                        en.getValue().size(),
                        en.getValue().stream().mapToInt(SkuDiagnosisRow::soldWindow).sum(),
                        en.getValue().stream().mapToInt(SkuDiagnosisRow::wfsAvail).sum()
                ))
                .toList();

        return new Summary(
                p0Ext.size(), p0Zero.size(), p1.size(), p2.size(), u10.size(),
                lucky.size(), normal.size(), missing.size(),
                p0Ext.size() + p0Zero.size() + p1.size() + p2.size(),
                p0Ext.size() + p0Zero.size() + p1.size(),
                certainWin, certainInv, round0(certainWin * annualFactor * fxRate),
                p0Win, p0Inv, p1Win, p1Inv,
                p2Win, p2Inv, round0(p2Win * annualFactor * fxRate),
                luckyWin, luckyInv, round0(luckyWin * annualFactor * fxRate),
                totalWin, totalInv, round0(totalWin * annualFactor * fxRate),
                reimbursedTotal, trackedCount, caseOpenedCount, retireRelistCount,
                spreadGroupCount, inversionCount,
                breakdown, tierDistribution
        );
    }

    private static List<StyleRollup> buildStyleRollups(List<SkuDiagnosisRow> rows) {
        Map<String, List<SkuDiagnosisRow>> byParent = rows.stream()
                .collect(Collectors.groupingBy(SkuDiagnosisRow::parentSku, LinkedHashMap::new, Collectors.toList()));
        List<StyleRollup> result = new ArrayList<>(byParent.size());
        for (Map.Entry<String, List<SkuDiagnosisRow>> entry : byParent.entrySet()) {
            String ps = entry.getKey();
            List<SkuDiagnosisRow> list = entry.getValue();
            String thumb = list.stream().map(SkuDiagnosisRow::imageUrl).filter(u -> u != null && !u.isBlank()).findFirst().orElse(null);
            String mode = list.getFirst().replenishmentMode();

            List<Double> fees = list.stream().map(SkuDiagnosisRow::effectiveBaseFee).filter(Objects::nonNull).sorted().toList();
            List<Double> wts = list.stream().map(SkuDiagnosisRow::weightLb).filter(w -> w != null && w > 0).sorted().toList();
            List<Double> ratios = list.stream().map(SkuDiagnosisRow::chargedFeeRatioPct).filter(Objects::nonNull).toList();

            Double minFee = fees.isEmpty() ? null : fees.getFirst();
            Double maxFee = fees.isEmpty() ? null : fees.getLast();
            Double medFee = median(fees);
            double spread = (minFee != null && maxFee != null) ? round2(maxFee - minFee) : 0.0;
            Double avgRatio = ratios.isEmpty() ? null : round1(ratios.stream().mapToDouble(Double::doubleValue).average().orElse(0));

            int p0 = (int) list.stream().filter(r -> BUCKET_EXTREME.equals(r.bucket()) || BUCKET_ZERO_WT.equals(r.bucket())).count();
            int p1 = (int) list.stream().filter(r -> BUCKET_DIM_TRAP.equals(r.bucket())).count();
            int p2 = (int) list.stream().filter(r -> BUCKET_BORDERLINE.equals(r.bucket())).count();
            int u10 = (int) list.stream().filter(r -> BUCKET_UNDER10.equals(r.bucket())).count();
            int lucky = (int) list.stream().filter(r -> BUCKET_LUCKY.equals(r.bucket())).count();
            int spreadCnt = (int) list.stream().filter(SkuDiagnosisRow::sameSizeSpreadFlag).map(SkuDiagnosisRow::size).distinct().count();
            int invCnt = (int) list.stream().filter(SkuDiagnosisRow::sizeInversionFlag).count();

            double certainWin = round2(list.stream()
                    .filter(r -> BUCKET_EXTREME.equals(r.bucket()) || BUCKET_ZERO_WT.equals(r.bucket()) || BUCKET_DIM_TRAP.equals(r.bucket()))
                    .mapToDouble(SkuDiagnosisRow::overpayWindowUsd).sum());
            double certainInv = round2(list.stream()
                    .filter(r -> BUCKET_EXTREME.equals(r.bucket()) || BUCKET_ZERO_WT.equals(r.bucket()) || BUCKET_DIM_TRAP.equals(r.bucket()))
                    .mapToDouble(SkuDiagnosisRow::invSavingsUsd).sum());
            double p2Win = round2(list.stream().filter(r -> BUCKET_BORDERLINE.equals(r.bucket())).mapToDouble(SkuDiagnosisRow::overpayWindowUsd).sum());
            double luckyWin = round2(list.stream().filter(r -> BUCKET_LUCKY.equals(r.bucket())).mapToDouble(SkuDiagnosisRow::protectedWindowUsd).sum());

            List<String> sizes = list.stream()
                    .map(SkuDiagnosisRow::size)
                    .distinct()
                    .sorted(Comparator.comparingInt(WfsFeeDiagnosisService::sizeRank).thenComparing(String::compareToIgnoreCase))
                    .toList();
            List<String> colors = list.stream()
                    .map(SkuDiagnosisRow::color)
                    .distinct()
                    .sorted(String::compareToIgnoreCase)
                    .toList();

            result.add(new StyleRollup(
                    ps, thumb, mode, list.size(), colors.size(), sizes.size(),
                    minFee, medFee, maxFee, spread,
                    wts.isEmpty() ? null : wts.getFirst(),
                    wts.isEmpty() ? null : wts.getLast(),
                    list.stream().mapToInt(SkuDiagnosisRow::soldWindow).sum(),
                    list.stream().mapToInt(SkuDiagnosisRow::wfsAvail).sum(),
                    avgRatio, p0, p1, p2, u10, lucky, spreadCnt, invCnt,
                    certainWin, certainInv, p2Win, luckyWin, sizes, colors
            ));
        }

        result.sort(Comparator
                .comparingInt((StyleRollup s) -> s.p0Count() > 0 ? 0 : (s.p1Count() > 0 ? 1 : (s.p2Count() > 0 ? 2 : 3)))
                .thenComparing(Comparator.comparingDouble((StyleRollup s) -> s.certainWindowUsd() + s.certainInvUsd() + s.p2WindowUsd() * 0.5).reversed())
                .thenComparing(Comparator.comparingDouble(StyleRollup::feeSpread).reversed())
                .thenComparing(StyleRollup::parentSku));
        return result;
    }

    // ---------- SQL Loaders (Automatically Scoped by WorkspaceSqlGuard) ----------

    private List<CatalogRow> loadActiveCatalog() {
        return jdbc.query("""
                SELECT UPPER(TRIM(sku)) AS sku,
                       UPPER(TRIM(COALESCE(NULLIF(parent_sku, ''), SUBSTRING_INDEX(sku, '-', 1)))) AS parent_sku,
                       TRIM(product_id) AS item_id,
                       TRIM(gtin) AS gtin,
                       TRIM(upc) AS upc,
                       product_name,
                       main_image_url,
                       item_url,
                       TRIM(color) AS color,
                       TRIM(size) AS size,
                       listing_status,
                       price,
                       buy_box_price,
                       delivery_fee,
                       purchase_cost,
                       COALESCE(wfs_available, 0) AS wfs_available,
                       COALESCE(review_count, 0) AS review_count,
                       average_rating
                  FROM wm_ads_product_record
                 WHERE current_version = 1
                   AND sku IS NOT NULL AND TRIM(sku) <> ''
                """, (rs, rowNum) -> new CatalogRow(
                rs.getString("sku"),
                rs.getString("parent_sku"),
                rs.getString("item_id"),
                rs.getString("gtin"),
                rs.getString("upc"),
                rs.getString("product_name"),
                rs.getString("main_image_url"),
                rs.getString("item_url"),
                rs.getString("color"),
                rs.getString("size"),
                rs.getString("listing_status"),
                "NORMAL",
                dbl(rs.getObject("price")),
                dbl(rs.getObject("buy_box_price")),
                dbl(rs.getObject("delivery_fee")),
                dbl(rs.getObject("purchase_cost")),
                rs.getInt("wfs_available"),
                rs.getInt("review_count"),
                dbl(rs.getObject("average_rating"))
        ));
    }

    private Map<String, String> loadParentLifecycle() {
        Map<String, String> map = new HashMap<>();
        try {
            jdbc.query("""
                    SELECT UPPER(TRIM(parent_sku)) AS parent_sku, replenishment_mode
                      FROM wm_ads_parent_lifecycle
                    """, (rs, rowNum) -> {
                String ps = rs.getString("parent_sku");
                String mode = rs.getString("replenishment_mode");
                if (ps != null && mode != null) map.put(ps, mode.strip().toUpperCase(Locale.ROOT));
                return null;
            });
        } catch (Exception ignored) {
        }
        return map;
    }

    private PeriodMeta loadLatestStoragePeriod() {
        List<PeriodMeta> rows = jdbc.query("""
                SELECT period_start, period_end, COUNT(DISTINCT UPPER(TRIM(sku))) AS sku_cnt
                  FROM wm_ads_wfs_storage_fee
                 GROUP BY period_start, period_end
                 ORDER BY period_end DESC, period_start DESC
                 LIMIT 1
                """, (rs, rowNum) -> new PeriodMeta(
                localDate(rs.getObject("period_start")),
                localDate(rs.getObject("period_end")),
                rs.getInt("sku_cnt")
        ));
        return rows.isEmpty() ? new PeriodMeta(null, null, 0) : rows.getFirst();
    }

    private PeriodMeta loadLatestSettlementPeriod() {
        List<PeriodMeta> rows = jdbc.query("""
                SELECT period_start, period_end,
                       COUNT(DISTINCT COALESCE(NULLIF(UPPER(TRIM(sku)), ''), NULLIF(TRIM(partner_gtin), ''))) AS sku_cnt
                  FROM wm_ads_wfs_fulfillment_fee
                 WHERE transaction_type = 'FulfillmentFee'
                 GROUP BY period_start, period_end
                 ORDER BY period_end DESC, period_start DESC
                 LIMIT 1
                """, (rs, rowNum) -> new PeriodMeta(
                localDate(rs.getObject("period_start")),
                localDate(rs.getObject("period_end")),
                rs.getInt("sku_cnt")
        ));
        return rows.isEmpty() ? new PeriodMeta(null, null, 0) : rows.getFirst();
    }

    private Map<String, DimSnapshot> loadLatestDimensions(Map<String, String> gtinToSku) {
        Map<String, DimSnapshot> map = new HashMap<>();
        jdbc.query("""
                SELECT UPPER(TRIM(sku)) AS sku, gtin, length_in, width_in, height_in, weight_lb,
                       std_daily_fee, period_start, period_end, source_file
                  FROM wm_ads_wfs_storage_fee
                 WHERE weight_lb IS NOT NULL OR length_in IS NOT NULL
                 ORDER BY period_end DESC, id DESC
                """, (rs, rowNum) -> {
            String rawSku = rs.getString("sku");
            String gtin = normalizeGtin(rs.getString("gtin"));
            DimSnapshot snap = new DimSnapshot(
                    dbl(rs.getObject("length_in")),
                    dbl(rs.getObject("width_in")),
                    dbl(rs.getObject("height_in")),
                    dbl(rs.getObject("weight_lb")),
                    dbl(rs.getObject("std_daily_fee")),
                    localDate(rs.getObject("period_start")),
                    localDate(rs.getObject("period_end")),
                    rs.getString("source_file")
            );
            if (rawSku != null && !rawSku.isBlank()) {
                map.putIfAbsent(rawSku, snap);
                map.putIfAbsent(stripWfsSuffix(rawSku), snap);
            }
            if (gtin != null) {
                String mapped = gtinToSku.get(gtin);
                if (mapped != null) map.putIfAbsent(mapped, snap);
            }
            return null;
        });
        return map;
    }

    private Map<String, SettlementFeeStat> loadSettlementFeeStats(Map<String, String> gtinToSku, LocalDate globalMaxPeriodEnd) {
        Map<String, List<Double>> latestBaseList = new HashMap<>();
        Map<String, List<Double>> latestRawList = new HashMap<>();
        Map<String, LocalDate> latestEndBySku = new HashMap<>();
        Map<String, Boolean> latestUnder10 = new HashMap<>();
        Map<String, List<Double>> histBaseList = new HashMap<>();

        LocalDate cutoff = globalMaxPeriodEnd != null ? globalMaxPeriodEnd.minusDays(180) : null;
        MapSqlParameterSource params = new MapSqlParameterSource();
        String dateClause = cutoff != null ? "AND period_end >= :cutoff" : "";
        if (cutoff != null) params.addValue("cutoff", cutoff);

        jdbc.query("""
                SELECT UPPER(TRIM(sku)) AS sku, partner_gtin, period_end, detail, qty, original_amount, net_payable
                  FROM wm_ads_wfs_fulfillment_fee
                 WHERE transaction_type = 'FulfillmentFee'
                   AND qty IS NOT NULL AND qty > 0
                """ + " " + dateClause + " ORDER BY period_end DESC, id DESC", params, (rs, rowNum) -> {
            String key = rs.getString("sku");
            if (key == null || key.isBlank()) {
                String g = normalizeGtin(rs.getString("partner_gtin"));
                key = g != null ? gtinToSku.get(g) : null;
            }
            if (key == null || key.isBlank()) return null;

            double qty = rs.getDouble("qty");
            if (qty <= 0) return null;
            Double orig = dbl(rs.getObject("original_amount"));
            Double net = dbl(rs.getObject("net_payable"));
            Double amt = (orig != null && Math.abs(orig) > 0.001) ? orig : net;
            if (amt == null || amt <= 0) return null;

            double rawUnit = amt / qty;
            String detail = rs.getString("detail");
            boolean isU10 = detail != null && detail.toLowerCase(Locale.ROOT).contains("under");
            double baseUnit = isU10 ? Math.max(0.0, rawUnit - UNDER_10_SURCHARGE) : rawUnit;
            LocalDate pEnd = localDate(rs.getObject("period_end"));

            LocalDate knownLatest = latestEndBySku.get(key);
            if (knownLatest == null) {
                latestEndBySku.put(key, pEnd);
                knownLatest = pEnd;
            }
            if (Objects.equals(knownLatest, pEnd)) {
                latestBaseList.computeIfAbsent(key, k -> new ArrayList<>()).add(baseUnit);
                latestRawList.computeIfAbsent(key, k -> new ArrayList<>()).add(rawUnit);
                if (isU10) latestUnder10.put(key, true);
            }
            if (!isU10) {
                List<Double> hist = histBaseList.computeIfAbsent(key, k -> new ArrayList<>());
                if (hist.size() < 40) hist.add(baseUnit);
            }
            return null;
        });

        Map<String, SettlementFeeStat> out = new HashMap<>();
        Set<String> allKeys = new HashSet<>();
        allKeys.addAll(latestBaseList.keySet());
        allKeys.addAll(histBaseList.keySet());
        for (String key : allKeys) {
            List<Double> lb = latestBaseList.getOrDefault(key, List.of()).stream().sorted().toList();
            List<Double> lr = latestRawList.getOrDefault(key, List.of()).stream().sorted().toList();
            List<Double> hb = histBaseList.getOrDefault(key, List.of()).stream().sorted().toList();
            SettlementFeeStat stat = new SettlementFeeStat(
                    median(lb), median(lr), median(hb),
                    latestEndBySku.get(key), Boolean.TRUE.equals(latestUnder10.get(key))
            );
            out.put(key, stat);
            out.putIfAbsent(stripWfsSuffix(key), stat);
        }
        return out;
    }

    private LocalDate loadMaxOrderDate() {
        List<LocalDate> dates = jdbc.query(
                "SELECT MAX(order_date) FROM wm_ads_order_record",
                (rs, rowNum) -> localDate(rs.getObject(1)));
        return dates.isEmpty() ? null : dates.getFirst();
    }

    private Map<String, VelocityStat> loadVelocity(LocalDate windowStart, LocalDate start30d) {
        Map<String, VelocityStat> map = new HashMap<>();
        jdbc.query("""
                SELECT UPPER(TRIM(sku)) AS sku,
                       COALESCE(SUM(quantity), 0) AS sold_win,
                       COALESCE(SUM(CASE WHEN order_date >= :start30d THEN quantity ELSE 0 END), 0) AS sold_30d,
                       COALESCE(SUM(COALESCE(item_cost, original_price, 0) * quantity), 0) AS rev_win
                  FROM wm_ads_order_record
                 WHERE order_date >= :windowStart
                   AND (status IS NULL OR status <> 'Canceled')
                   AND sku IS NOT NULL AND TRIM(sku) <> ''
                 GROUP BY UPPER(TRIM(sku))
                """, new MapSqlParameterSource()
                        .addValue("windowStart", windowStart)
                        .addValue("start30d", start30d),
                (rs, rowNum) -> {
                    String sku = rs.getString("sku");
                    VelocityStat st = new VelocityStat(
                            rs.getInt("sold_win"),
                            rs.getInt("sold_30d"),
                            rs.getDouble("rev_win")
                    );
                    map.put(sku, st);
                    return null;
                });
        return map;
    }

    private Map<String, ActionRecord> loadActions() {
        Map<String, ActionRecord> map = new HashMap<>();
        jdbc.query("""
                SELECT UPPER(TRIM(sku)) AS sku, parent_sku, action_status, case_id,
                       actual_weight_g, reimbursed_usd, note, updated_by, updated_at
                  FROM wm_ads_wfs_fee_diagnosis_action
                """, (rs, rowNum) -> {
            String sku = rs.getString("sku");
            Timestamp ts = rs.getTimestamp("updated_at");
            map.put(sku, new ActionRecord(
                    sku, rs.getString("parent_sku"), rs.getString("action_status"),
                    rs.getString("case_id"), dbl(rs.getObject("actual_weight_g")),
                    dbl(rs.getObject("reimbursed_usd")), rs.getString("note"),
                    rs.getString("updated_by"), ts == null ? null : ts.toLocalDateTime().toString()
            ));
            return null;
        });
        return map;
    }

    // ---------- English Seller Center Case Template ----------

    private String buildEnglishCaseTemplate(String sku, Map<String, Object> cat,
                                            List<StorageHistoryRow> storageHistory,
                                            List<Map<String, Object>> siblings) {
        String itemId = strOr(cat.get("product_id"), "N/A");
        String gtin = strOr(cat.get("gtin"), strOr(cat.get("upc"), "N/A"));
        String color = strOr(cat.get("color"), "");
        String size = strOr(cat.get("size"), "");
        StorageHistoryRow latest = storageHistory.isEmpty() ? null : storageHistory.getFirst();

        StringBuilder sb = new StringBuilder();
        sb.append("Subject: Request WFS Cubiscan Re-measurement & Fulfillment/Storage Fee Dispute - SKU: ").append(sku).append("\n\n");
        sb.append("Hello Walmart WFS Support Team,\n\n");
        sb.append("We kindly request a physical Cubiscan re-measurement (single sellable unit, NOT master carton/multi-pack) ");
        sb.append("and a retroactive WFS fulfillment & storage fee adjustment for the following apparel item:\n\n");
        sb.append("- Seller SKU: ").append(sku).append("\n");
        sb.append("- Walmart Item ID: ").append(itemId).append("\n");
        sb.append("- GTIN: ").append(gtin).append("\n");
        if (!color.isEmpty() || !size.isEmpty()) {
            sb.append("- Variant: ").append(color).append(" / Size ").append(size).append("\n");
        }
        if (latest != null) {
            sb.append(String.format(Locale.US,
                    "- Current WFS Recorded Dimensions (%s): %.2f x %.2f x %.2f in | Weight: %.2f lb (Dim Wt: %.2f lb)%n",
                    latest.periodEnd() != null ? latest.periodEnd() : "latest",
                    nz(latest.lengthIn()), nz(latest.widthIn()), nz(latest.heightIn()),
                    nz(latest.weightLb()), nz(latest.dimWt139())));
        }

        // Historical prior normal weight if it spiked
        if (latest != null && latest.weightLb() != null) {
            StorageHistoryRow lowerHist = storageHistory.stream().skip(1)
                    .filter(r -> r.weightLb() != null && r.weightLb() > 0.3 && r.weightLb() < latest.weightLb() * 0.7)
                    .findFirst().orElse(null);
            if (lowerHist != null) {
                sb.append(String.format(Locale.US,
                        "- Previous WFS Recorded Measurement (%s): %.2f x %.2f x %.2f in | Weight: %.2f lb (proving sudden over-measurement)%n",
                        lowerHist.periodEnd(), nz(lowerHist.lengthIn()), nz(lowerHist.widthIn()), nz(lowerHist.heightIn()), nz(lowerHist.weightLb())));
            }
        }

        if (!siblings.isEmpty()) {
            sb.append("\nReference sibling variants (same garment style & size, identical fabric/packaging):\n");
            for (Map<String, Object> sib : siblings) {
                sb.append(String.format(Locale.US,
                        "  * %s (Item ID: %s) — %.2f x %.2f x %.2f in | %.2f lb | Fee: $%.2f%n",
                        strOr(sib.get("sku"), ""), strOr(sib.get("item_id"), "N/A"),
                        nz(dbl(sib.get("length_in"))), nz(dbl(sib.get("width_in"))), nz(dbl(sib.get("height_in"))),
                        nz(dbl(sib.get("weight_lb"))), nz(dbl(sib.get("delivery_fee")))));
            }
        }

        sb.append("\nIt appears this single poly-bagged apparel item was mistakenly scanned inside a stacked bundle or oversized carton. ");
        sb.append("Please:\n");
        sb.append("1. Re-weigh and re-measure one individual unit at the fulfillment center using Cubiscan.\n");
        sb.append("2. Update the item's WFS dimensions/weight and shipping weight tier accordingly.\n");
        sb.append("3. Reimburse any overcharged WFS fulfillment and monthly storage fees billed under the incorrect measurement.\n\n");
        sb.append("Thank you for your assistance!\n");
        return sb.toString();
    }

    // ---------- Excel Export Helpers ----------

    private void writeSummarySheet(Sheet sheet, OverviewResponse data, ExportStyles s) {
        int r = 0;
        Row title = sheet.createRow(r++);
        title.setHeightInPoints(26);
        Cell tc = title.createCell(0);
        tc.setCellValue("WFS 配送费诊断汇总报告");
        tc.setCellStyle(s.title);

        Row sub = sheet.createRow(r++);
        sub.createCell(0).setCellValue(String.format(Locale.US,
                "销量窗口：%d 天（%s ~ %s） | Storage 截至：%s | Settlement 截至：%s | 汇率：%.2f | 模型命中率：%.1f%% (%d/%d)",
                data.meta().windowDays(),
                data.meta().orderDateStart(), data.meta().orderDateEnd(),
                data.meta().latestStoragePeriodEnd(), data.meta().latestSettlementPeriodEnd(),
                data.meta().fxRate(), data.meta().modelAccuracyPct(),
                data.meta().modelMatchedSkus(), data.meta().modelEvaluatedSkus()));
        r++;

        String[] headers = {"诊断分类", "优先级", "SKU 数", "涉及款数", data.meta().windowDays() + "天销量", "当前在库",
                data.meta().windowDays() + "天金额(USD)", "在库金额(USD)", "年化折算(CNY)"};
        Row hRow = sheet.createRow(r++);
        hRow.setHeightInPoints(22);
        for (int i = 0; i < headers.length; i++) {
            Cell c = hRow.createCell(i);
            c.setCellValue(headers[i]);
            c.setCellStyle(s.header);
        }
        for (BucketSummary b : data.summary().bucketBreakdown()) {
            Row row = sheet.createRow(r++);
            row.createCell(0).setCellValue(b.label());
            row.createCell(1).setCellValue(b.priority());
            setInt(row.createCell(2), b.skuCount(), s.integer);
            setInt(row.createCell(3), b.styleCount(), s.integer);
            setInt(row.createCell(4), b.soldUnits(), s.integer);
            setInt(row.createCell(5), b.wfsAvail(), s.integer);
            setMoney(row.createCell(6), b.windowUsd(), s.usd);
            setMoney(row.createCell(7), b.invUsd(), s.usd);
            setMoney(row.createCell(8), b.annualizedCny(), s.cny);
        }
        r++;
        Row note = sheet.createRow(r);
        note.createCell(0).setCellValue("注：Walmart WFS 服饰类自动叠加 +0.25 lb 包装耗材重，故 $3.95 真实门槛为实重 ≤ 0.75 lb (340.2g) 且豁免体积重；幸运低档列示金额为反向误测省下的金额，严禁重测/重上。");

        int[] widths = {22, 10, 10, 10, 12, 10, 16, 15, 16};
        for (int i = 0; i < widths.length; i++) sheet.setColumnWidth(i, widths[i] * 256);
    }

    private void writeSkuSheet(Sheet sheet, List<SkuDiagnosisRow> rows, int windowDays, ExportStyles s, boolean includeCaseTip) {
        List<String> cols = new ArrayList<>(List.of(
                "诊断分类", "优先级", "款号", "SKU", "Item ID", "GTIN", "颜色", "尺码",
                "售价($)", "当前基础配送费($)", "实扣含附加费($)", "目标档位($)", "单件可省/反省($)", "配送费占比(%)",
                "实测重(lb)", "实测重(g)", "超0.75lb克数(g)", "长(in)", "宽(in)", "高(in)", "体积重(lb)", "体积膨胀倍数",
                windowDays + "天销量", "WFS在库", "评论数",
                windowDays + "天可省/反省($)", "在库可省/反省($)",
                "尺码倒挂", "同码异色差价", "淘汰/重上候选", "建议动作", "诊断依据",
                "人工状态", "Case号", "实称克重(g)", "已追赔($)", "备注"
        ));
        if (includeCaseTip) cols.add("英文申诉建议摘要");

        Row hRow = sheet.createRow(0);
        hRow.setHeightInPoints(22);
        for (int i = 0; i < cols.size(); i++) {
            Cell c = hRow.createCell(i);
            c.setCellValue(cols.get(i));
            c.setCellStyle(s.header);
        }
        sheet.createFreezePane(4, 1);

        int rIdx = 1;
        for (SkuDiagnosisRow r : rows) {
            Row row = sheet.createRow(rIdx++);
            boolean isLucky = BUCKET_LUCKY.equals(r.bucket());
            int c = 0;
            row.createCell(c++).setCellValue(r.bucketLabel());
            row.createCell(c++).setCellValue(r.priority());
            row.createCell(c++).setCellValue(strOr(r.parentSku(), ""));
            row.createCell(c++).setCellValue(strOr(r.sku(), ""));
            row.createCell(c++).setCellValue(strOr(r.itemId(), ""));
            row.createCell(c++).setCellValue(strOr(r.gtin(), ""));
            row.createCell(c++).setCellValue(strOr(r.color(), ""));
            row.createCell(c++).setCellValue(strOr(r.size(), ""));
            setOptMoney(row.createCell(c++), r.effectivePrice(), s.usd);
            setOptMoney(row.createCell(c++), r.effectiveBaseFee(), s.usd);
            setOptMoney(row.createCell(c++), r.chargedFee(), s.usd);
            setOptMoney(row.createCell(c++), r.targetFee(), s.usd);
            setMoney(row.createCell(c++), isLucky ? r.protectedPerUnitUsd() : r.savingPerUnitUsd(), s.usd);
            setOptDec(row.createCell(c++), r.chargedFeeRatioPct(), s.dec1);
            setOptDec(row.createCell(c++), r.weightLb(), s.dec2);
            setOptDec(row.createCell(c++), r.weightG(), s.dec1);
            setOptDec(row.createCell(c++), r.overCutoffGrams(), s.dec1);
            setOptDec(row.createCell(c++), r.lengthIn(), s.dec2);
            setOptDec(row.createCell(c++), r.widthIn(), s.dec2);
            setOptDec(row.createCell(c++), r.heightIn(), s.dec2);
            setOptDec(row.createCell(c++), r.dimWt139(), s.dec2);
            setOptDec(row.createCell(c++), r.storageVolumeMultiplier(), s.dec2);
            setInt(row.createCell(c++), r.soldWindow(), s.integer);
            setInt(row.createCell(c++), r.wfsAvail(), s.integer);
            setInt(row.createCell(c++), r.reviewCount(), s.integer);
            setMoney(row.createCell(c++), isLucky ? r.protectedWindowUsd() : r.overpayWindowUsd(), s.usd);
            setMoney(row.createCell(c++), isLucky ? r.protectedInvUsd() : r.invSavingsUsd(), s.usd);
            row.createCell(c++).setCellValue(r.sizeInversionFlag() ? strOr(r.sizeInversionDetail(), "是") : "");
            row.createCell(c++).setCellValue(r.sameSizeSpreadFlag() ? "是" : "");
            row.createCell(c++).setCellValue(r.retireRelistCandidate() ? "候选" : "");
            row.createCell(c++).setCellValue(r.recommendedActionLabel());
            row.createCell(c++).setCellValue(r.diagnosticReason());
            row.createCell(c++).setCellValue(actionStatusZh(r.actionStatus()));
            row.createCell(c++).setCellValue(strOr(r.caseId(), ""));
            setOptDec(row.createCell(c++), r.actualWeightG(), s.dec1);
            setOptMoney(row.createCell(c++), r.reimbursedUsd(), s.usd);
            row.createCell(c++).setCellValue(strOr(r.note(), ""));
            if (includeCaseTip) {
                row.createCell(c).setCellValue(String.format(Locale.US,
                        "Request WFS Cubiscan re-measurement for single unit SKU %s (Item %s, GTIN %s). Currently billed $%.2f at %.2f lb (%.1fx%.1fx%.1f in); sibling same-size peer median is %.2f lb ($%.2f).",
                        r.sku(), strOr(r.itemId(), "N/A"), strOr(r.gtin(), "N/A"),
                        nz(r.effectiveBaseFee()), nz(r.weightLb()), nz(r.lengthIn()), nz(r.widthIn()), nz(r.heightIn()),
                        nz(r.peerSizeMedianWtLb()), nz(r.targetFee())));
            }
        }
        sheet.setColumnWidth(0, 16 * 256);
        sheet.setColumnWidth(2, 13 * 256);
        sheet.setColumnWidth(3, 38 * 256);
        sheet.setColumnWidth(4, 15 * 256);
        sheet.setColumnWidth(5, 17 * 256);
        sheet.setColumnWidth(6, 18 * 256);
        sheet.setColumnWidth(30, 22 * 256);
        sheet.setColumnWidth(31, 46 * 256);
        if (includeCaseTip) sheet.setColumnWidth(cols.size() - 1, 56 * 256);
    }

    private static final class ExportStyles {
        final CellStyle title;
        final CellStyle header;
        final CellStyle usd;
        final CellStyle cny;
        final CellStyle integer;
        final CellStyle dec1;
        final CellStyle dec2;

        ExportStyles(XSSFWorkbook wb) {
            DataFormat fmt = wb.createDataFormat();
            Font tf = wb.createFont();
            tf.setBold(true);
            tf.setFontHeightInPoints((short) 14);
            title = wb.createCellStyle();
            title.setFont(tf);

            XSSFCellStyle hs = wb.createCellStyle();
            hs.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 245, (byte) 245, (byte) 247}, null));
            hs.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            hs.setBorderBottom(BorderStyle.THIN);
            hs.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
            hs.setAlignment(HorizontalAlignment.CENTER);
            hs.setVerticalAlignment(VerticalAlignment.CENTER);
            Font hf = wb.createFont();
            hf.setBold(true);
            hs.setFont(hf);
            header = hs;

            usd = wb.createCellStyle();
            usd.setDataFormat(fmt.getFormat("$#,##0.00"));
            cny = wb.createCellStyle();
            cny.setDataFormat(fmt.getFormat("¥#,##0"));
            integer = wb.createCellStyle();
            integer.setDataFormat(fmt.getFormat("#,##0"));
            dec1 = wb.createCellStyle();
            dec1.setDataFormat(fmt.getFormat("0.0"));
            dec2 = wb.createCellStyle();
            dec2.setDataFormat(fmt.getFormat("0.00"));
        }
    }

    private static void setInt(Cell cell, int v, CellStyle st) {
        cell.setCellValue(v);
        cell.setCellStyle(st);
    }

    private static void setMoney(Cell cell, double v, CellStyle st) {
        cell.setCellValue(v);
        cell.setCellStyle(st);
    }

    private static void setOptMoney(Cell cell, Double v, CellStyle st) {
        if (v != null) {
            cell.setCellValue(v);
            cell.setCellStyle(st);
        }
    }

    private static void setOptDec(Cell cell, Double v, CellStyle st) {
        if (v != null) {
            cell.setCellValue(v);
            cell.setCellStyle(st);
        }
    }

    // ---------- Generic Utilities ----------

    private static String actionStatusZh(String status) {
        if (status == null) return "待处理";
        return switch (status) {
            case "WEIGHING" -> "待实称复核";
            case "CASE_OPENED" -> "已开 Case 重测";
            case "REPACK" -> "改包装翻单";
            case "RETIRE_RELIST" -> "淘汰 / 换标重上";
            case "PROTECTED" -> "保护勿动";
            case "PRICE_ADJUST" -> "调价避附加费";
            case "RESOLVED" -> "已解决/已降档";
            case "IGNORED" -> "暂不处理";
            default -> "待处理";
        };
    }

    private static String normalizeStatus(String raw) {
        String s = raw == null ? "PENDING" : raw.strip().toUpperCase(Locale.ROOT);
        if (!VALID_ACTION_STATUSES.contains(s)) {
            throw new IllegalArgumentException("不支持的处置状态：" + raw);
        }
        return s;
    }

    private static String currentActor() {
        return WorkspaceContext.current().map(WorkspacePrincipal::username).map(u -> truncate(u, 64)).orElse("system");
    }

    private static String normalizeSku(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return truncate(raw.strip().toUpperCase(Locale.ROOT), 180);
    }

    private static String stripWfsSuffix(String sku) {
        return sku == null ? "" : sku.replaceFirst("(?i)-WFS\\d*$", "");
    }

    private static String deriveParentSku(String sku) {
        int dash = sku.indexOf('-');
        return truncate((dash > 0 ? sku.substring(0, dash) : sku).strip().toUpperCase(Locale.ROOT), 80);
    }

    private static String normalizeGtin(String value) {
        if (value == null || value.isBlank()) return null;
        String clean = value.replaceAll("[^0-9]", "").replaceFirst("^0+(?!$)", "");
        return clean.isBlank() ? null : clean;
    }

    private static String normSize(String size) {
        return size == null || size.isBlank() ? "UNKNOWN" : size.strip().toUpperCase(Locale.ROOT);
    }

    private static String normColor(String color) {
        return color == null || color.isBlank() ? "UNKNOWN" : color.strip().toUpperCase(Locale.ROOT);
    }

    private static int sizeRank(String size) {
        if (size == null || size.isBlank()) return 99;
        String key = size.strip().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        Integer exact = SIZE_ORDER.get(key);
        if (exact != null) return exact;
        String compact = key.replace(" ", "");
        return SIZE_ORDER.getOrDefault(compact, 90);
    }

    private static String displayOrDash(String value) {
        return value == null || value.isBlank() ? "—" : value.strip();
    }

    private static String str(Object value) {
        return value == null ? null : value.toString().strip();
    }

    private static String strOr(Object value, String fallback) {
        String s = str(value);
        return s == null || s.isEmpty() ? fallback : s;
    }

    private static String trimToNull(String value, int maxLen) {
        if (value == null || value.isBlank()) return null;
        return truncate(value.strip(), maxLen);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) return null;
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static Double dbl(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal bd) return bd.doubleValue();
        if (value instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(value.toString().strip());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Double firstPositive(Double a, Double b) {
        if (a != null && a > 0) return round2(a);
        if (b != null && b > 0) return round2(b);
        return null;
    }

    private static double nz(Double v) {
        return v == null ? 0.0 : v;
    }

    private static LocalDate localDate(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDate ld) return ld;
        if (value instanceof Date d) return d.toLocalDate();
        return LocalDate.parse(value.toString().substring(0, 10));
    }

    private static Double median(List<Double> sorted) {
        if (sorted == null || sorted.isEmpty()) return null;
        int n = sorted.size();
        double m = (n % 2 == 1) ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2.0;
        return round3(m);
    }

    private static double sumOverpayWin(List<SkuDiagnosisRow> list) {
        return list.stream().mapToDouble(SkuDiagnosisRow::overpayWindowUsd).sum();
    }

    private static double sumInvSave(List<SkuDiagnosisRow> list) {
        return list.stream().mapToDouble(SkuDiagnosisRow::invSavingsUsd).sum();
    }

    private static double round0(double v) {
        return Math.round(v);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static Double round2Obj(Double v) {
        return v == null ? null : round2(v);
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    // ---------- Internal Records ----------

    private record BucketMeta(String key, String label, String shortLabel, String priority, int order) {}

    private record PeriodMeta(LocalDate start, LocalDate end, int skuCount) {}

    private record CatalogRow(
            String sku, String parentSku, String itemId, String gtin, String upc,
            String productName, String mainImageUrl, String itemUrl,
            String color, String size, String listingStatus, String replenishmentMode,
            Double price, Double buyBoxPrice, Double catalogFee, Double purchaseCost,
            int wfsAvailable, int reviewCount, Double averageRating
    ) {
        CatalogRow withLifecycle(String mode) {
            return new CatalogRow(sku, parentSku, itemId, gtin, upc, productName, mainImageUrl, itemUrl,
                    color, size, listingStatus, mode, price, buyBoxPrice, catalogFee, purchaseCost,
                    wfsAvailable, reviewCount, averageRating);
        }
    }

    private record DimSnapshot(
            Double lengthIn, Double widthIn, Double heightIn, Double weightLb,
            Double stdDailyFee, LocalDate periodStart, LocalDate periodEnd, String sourceFile
    ) {}

    private record SettlementFeeStat(
            Double latestBaseFee, Double latestRawFee, Double histBaseFee,
            LocalDate latestPeriodEnd, boolean recentHasUnder10
    ) {}

    private record VelocityStat(int soldWindow, int sold30d, double revenueWindow) {
        static final VelocityStat ZERO = new VelocityStat(0, 0, 0.0);
    }

    private record EnrichedSku(
            CatalogRow cat, DimSnapshot dim, SettlementFeeStat settle, VelocityStat vel, ActionRecord action,
            Double effPrice, Double catFee, Double recentActualBase, Double histActualBase,
            Double effectiveBaseFee, Double chargedFee, String feeSource, boolean hasUnder10Surcharge,
            Double lenIn, Double widIn, Double hgtIn, Double wtLb, Double volCuIn, Double dimWt139,
            Double billableWt, boolean dimDominates, Double predictedFee, Boolean modelMatched
    ) {}

    private record PeerBench(
            Double medianWtLb, Double medianDimWt, Double medianVolCuIn, Double medianFee,
            Double minNonLuckyFee, int totalCount, int cleanCount, double colorSpread
    ) {}

    // ---------- Public API DTOs ----------

    public record OverviewResponse(
            Meta meta,
            Summary summary,
            List<StyleRollup> styles,
            List<SkuDiagnosisRow> skus
    ) {}

    public record Meta(
            int windowDays,
            double fxRate,
            boolean hideClearance,
            LocalDate orderDateStart,
            LocalDate orderDateEnd,
            LocalDate latestStoragePeriodStart,
            LocalDate latestStoragePeriodEnd,
            int storageSkuCount,
            LocalDate latestSettlementPeriodStart,
            LocalDate latestSettlementPeriodEnd,
            int settlementSkuCount,
            int totalCatalogSkus,
            int hiddenClearanceSkus,
            int activeSkus,
            int activeStyles,
            int dimCoveredSkus,
            double dimCoveragePct,
            int feeCoveredSkus,
            double feeCoveragePct,
            int modelMatchedSkus,
            int modelEvaluatedSkus,
            double modelAccuracyPct,
            double dunnageLb,
            double tier1CutoffLb,
            double tier1CutoffG,
            double dimDivisor,
            String generatedAt
    ) {}

    public record Summary(
            int p0ExtremeCount,
            int p0ZeroWeightCount,
            int p1DimTrapCount,
            int p2BorderlineCount,
            int under10Count,
            int luckyLowCount,
            int normalCount,
            int missingCount,
            int actionableCount,
            int certainCount,
            double certainOverpayWindowUsd,
            double certainInvSavingsUsd,
            double certainAnnualizedCny,
            double p0OverpayWindowUsd,
            double p0InvSavingsUsd,
            double p1OverpayWindowUsd,
            double p1InvSavingsUsd,
            double p2OverpayWindowUsd,
            double p2InvSavingsUsd,
            double p2AnnualizedCny,
            double luckyProtectedWindowUsd,
            double luckyProtectedInvUsd,
            double luckyAnnualizedCny,
            double totalOverpayWindowUsd,
            double totalInvSavingsUsd,
            double totalAnnualizedCny,
            double reimbursedTotalUsd,
            int trackedSkuCount,
            int caseOpenedCount,
            int retireRelistCount,
            int sameSizeSpreadGroupCount,
            int sizeInversionSkuCount,
            List<BucketSummary> bucketBreakdown,
            List<TierStat> tierDistribution
    ) {}

    public record BucketSummary(
            String key,
            String label,
            String shortLabel,
            String priority,
            int skuCount,
            int styleCount,
            int soldUnits,
            int wfsAvail,
            double windowUsd,
            double invUsd,
            double annualizedCny
    ) {}

    public record TierStat(
            double feeTier,
            int skuCount,
            int soldUnits,
            int wfsAvail
    ) {}

    public record StyleRollup(
            String parentSku,
            String imageUrl,
            String replenishmentMode,
            int skuCount,
            int colorCount,
            int sizeCount,
            Double minFee,
            Double medianFee,
            Double maxFee,
            double feeSpread,
            Double minWtLb,
            Double maxWtLb,
            int soldWindow,
            int wfsAvail,
            Double avgFeeRatioPct,
            int p0Count,
            int p1Count,
            int p2Count,
            int under10Count,
            int luckyCount,
            int spreadGroupCount,
            int inversionCount,
            double certainWindowUsd,
            double certainInvUsd,
            double p2WindowUsd,
            double luckyWindowUsd,
            List<String> sizes,
            List<String> colors
    ) {}

    public record SkuDiagnosisRow(
            String sku,
            String parentSku,
            String itemId,
            String gtin,
            String color,
            String size,
            int sizeRank,
            String imageUrl,
            String itemUrl,
            String productName,
            String listingStatus,
            String replenishmentMode,
            Double price,
            Double buyBoxPrice,
            Double effectivePrice,
            Double purchaseCost,
            int reviewCount,
            Double averageRating,
            int wfsAvail,
            int soldWindow,
            int sold30d,
            double revenueWindow,
            Double effectiveBaseFee,
            Double chargedFee,
            Double catalogFee,
            Double latestActualBaseFee,
            Double historicalActualBaseFee,
            String feeSource,
            boolean hasUnder10Surcharge,
            Double predictedFee,
            Boolean modelMatched,
            Double feeRatioPct,
            Double chargedFeeRatioPct,
            Double lengthIn,
            Double widthIn,
            Double heightIn,
            Double weightLb,
            Double weightG,
            Double volumeCuIn,
            Double dimWt139,
            Double billableWtWithDunnage,
            boolean dimDominates,
            LocalDate dimPeriodEnd,
            String dimSourceFile,
            Double stdDailyStorageFee,
            Double storageVolumeMultiplier,
            Double peerSizeMedianFee,
            Double peerSizeMedianWtLb,
            Double peerSizeMedianDimWt,
            Double peerSizeMinNonLuckyFee,
            int peerSizeCount,
            double peerSizeColorSpread,
            Double parentMedianWtLb,
            Double parentMedianFee,
            String bucket,
            String bucketLabel,
            String priority,
            Double targetFee,
            double savingPerUnitUsd,
            double overpayWindowUsd,
            double invSavingsUsd,
            double protectedPerUnitUsd,
            double protectedWindowUsd,
            double protectedInvUsd,
            Double overCutoffGrams,
            String diagnosticReason,
            String recommendedAction,
            String recommendedActionLabel,
            boolean retireRelistCandidate,
            boolean sameSizeSpreadFlag,
            boolean sizeInversionFlag,
            String sizeInversionDetail,
            String actionStatus,
            String caseId,
            Double actualWeightG,
            Boolean actualWeightFitsTier1,
            Double reimbursedUsd,
            String note,
            String updatedBy,
            String actionUpdatedAt,
            boolean hasSavedAction
    ) {}

    public record StorageHistoryRow(
            LocalDate periodStart,
            LocalDate periodEnd,
            Double lengthIn,
            Double widthIn,
            Double heightIn,
            Double weightLb,
            Double volumeCuIn,
            Double dimWt139,
            Double stdDailyFee,
            Double finalStorageFee,
            Double stdAvgUnits,
            String sourceFile
    ) {}

    public record SettlementHistoryRow(
            LocalDate periodStart,
            LocalDate periodEnd,
            boolean hasUnder10,
            int txnCount,
            int totalQty,
            Double avgUnitFee,
            Double minUnitFee,
            Double maxUnitFee
    ) {}

    public record SkuHistoryResponse(
            String sku,
            List<StorageHistoryRow> storageHistory,
            List<SettlementHistoryRow> settlementHistory,
            String caseTemplateEn
    ) {}

    public record ActionRecord(
            String sku,
            String parentSku,
            String actionStatus,
            String caseId,
            Double actualWeightG,
            Double reimbursedUsd,
            String note,
            String updatedBy,
            String updatedAt
    ) {}

    public record ActionUpsertRequest(
            String sku,
            String parentSku,
            String actionStatus,
            String caseId,
            Double actualWeightG,
            Double reimbursedUsd,
            String note
    ) {}

    public record BatchActionRequest(
            List<String> skus,
            String actionStatus,
            String note
    ) {}
}
