package com.ai.walmartads.importing.application;

import com.ai.walmartads.importing.domain.ReturnOrderRecord;
import com.ai.walmartads.importing.repository.ReturnOrderRecordRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Computes a concise month-level and parent-SKU-level change summary when importing
 * a Walmart monthly {@code Customer returns-YYYYMM.xlsx} report.
 */
public record ReturnImportSummary(
        String reportMonth,
        String mode,
        String previousImportedAt,
        int oldRowCount,
        int newRowCount,
        int rowDelta,
        int oldInvoicedQty,
        int newInvoicedQty,
        int invoicedQtyDelta,
        int oldPendingZeroRows,
        int newPendingZeroRows,
        int pendingZeroRowsDelta,
        BigDecimal oldRefundAmount,
        BigDecimal newRefundAmount,
        BigDecimal refundAmountDelta,
        int addedOrders,
        int removedOrders,
        int settledPendingOrders,
        int changedParentCount,
        List<ParentDelta> topParentChanges
) {

    public static final String MODE_NEW = "NEW";
    public static final String MODE_UPDATED = "UPDATED";
    public static final String MODE_UNCHANGED = "UNCHANGED";
    private static final String INVOICED_STATUS = "RETURN_INVOICED";
    private static final int MAX_PARENT_CHANGES = 15;

    public record ParentDelta(
            String parentSku,
            int oldQty,
            int newQty,
            int deltaQty,
            int oldPendingRows,
            int newPendingRows,
            BigDecimal refundAmountDelta
    ) {
    }

    public static ReturnImportSummary summarize(
            LocalDate reportDate,
            LocalDateTime previousImportedAt,
            List<ReturnOrderRecord> previousRows,
            List<ReturnOrderRecord> currentRows,
            boolean unchanged
    ) {
        return summarizeSnapshots(
                reportDate,
                previousImportedAt,
                toSnapshots(previousRows),
                toSnapshots(currentRows),
                unchanged
        );
    }

    public static ReturnImportSummary summarizeWithPreviousSnapshots(
            LocalDate reportDate,
            LocalDateTime previousImportedAt,
            List<ReturnOrderRecordRepository.RowSnapshot> previousSnapshots,
            List<ReturnOrderRecord> currentRows
    ) {
        return summarizeSnapshots(
                reportDate,
                previousImportedAt,
                previousSnapshots,
                toSnapshots(currentRows),
                false
        );
    }

    public static ReturnImportSummary summarizeSnapshots(
            LocalDate reportDate,
            LocalDateTime previousImportedAt,
            List<ReturnOrderRecordRepository.RowSnapshot> previousRows,
            List<ReturnOrderRecordRepository.RowSnapshot> currentRows,
            boolean unchanged
    ) {
        String month = reportDate == null ? "" : YearMonth.from(reportDate).toString();
        List<ReturnOrderRecordRepository.RowSnapshot> oldList = previousRows == null ? List.of() : previousRows;
        List<ReturnOrderRecordRepository.RowSnapshot> newList = currentRows == null ? List.of() : currentRows;

        if (unchanged) {
            Stats stats = collectStats(newList);
            return new ReturnImportSummary(
                    month,
                    MODE_UNCHANGED,
                    previousImportedAt == null ? null : previousImportedAt.toString(),
                    stats.rowCount,
                    stats.rowCount,
                    0,
                    stats.invoicedQty,
                    stats.invoicedQty,
                    0,
                    stats.pendingZeroRows,
                    stats.pendingZeroRows,
                    0,
                    scale2(stats.refundAmount),
                    scale2(stats.refundAmount),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    0,
                    0,
                    0,
                    0,
                    List.of()
            );
        }

        boolean isNew = previousImportedAt == null && oldList.isEmpty();
        String mode = isNew ? MODE_NEW : MODE_UPDATED;
        Stats oldStats = collectStats(oldList);
        Stats newStats = collectStats(newList);

        int addedOrders = 0;
        int removedOrders = 0;
        int settledPendingOrders = 0;

        for (Map.Entry<String, BigDecimal> entry : newStats.qtyByBusinessKey.entrySet()) {
            BigDecimal prevQty = oldStats.qtyByBusinessKey.get(entry.getKey());
            if (prevQty == null) {
                addedOrders++;
            } else if (isZero(prevQty) && entry.getValue().signum() > 0) {
                settledPendingOrders++;
            }
        }
        for (String oldKey : oldStats.qtyByBusinessKey.keySet()) {
            if (!newStats.qtyByBusinessKey.containsKey(oldKey)) {
                removedOrders++;
            }
        }

        Set<String> allParents = new HashSet<>(oldStats.byParent.keySet());
        allParents.addAll(newStats.byParent.keySet());
        List<ParentDelta> parentChanges = new ArrayList<>();
        for (String parent : allParents) {
            ParentStats oldP = oldStats.byParent.getOrDefault(parent, ParentStats.EMPTY);
            ParentStats newP = newStats.byParent.getOrDefault(parent, ParentStats.EMPTY);
            int deltaQty = newP.invoicedQty - oldP.invoicedQty;
            int deltaPending = newP.pendingZeroRows - oldP.pendingZeroRows;
            BigDecimal deltaAmt = scale2(newP.refundAmount.subtract(oldP.refundAmount));
            if (deltaQty != 0 || deltaPending != 0) {
                parentChanges.add(new ParentDelta(
                        parent,
                        oldP.invoicedQty,
                        newP.invoicedQty,
                        deltaQty,
                        oldP.pendingZeroRows,
                        newP.pendingZeroRows,
                        deltaAmt
                ));
            }
        }
        parentChanges.sort(Comparator
                .comparingInt((ParentDelta d) -> Math.abs(d.deltaQty())).reversed()
                .thenComparingInt(d -> Math.abs(d.newPendingRows() - d.oldPendingRows())).reversed()
                .thenComparingInt(ParentDelta::newQty).reversed()
                .thenComparing(ParentDelta::parentSku));

        int changedParentCount = parentChanges.size();
        List<ParentDelta> topChanges = parentChanges.size() > MAX_PARENT_CHANGES
                ? List.copyOf(parentChanges.subList(0, MAX_PARENT_CHANGES))
                : List.copyOf(parentChanges);

        return new ReturnImportSummary(
                month,
                mode,
                previousImportedAt == null ? null : previousImportedAt.toString(),
                oldStats.rowCount,
                newStats.rowCount,
                newStats.rowCount - oldStats.rowCount,
                oldStats.invoicedQty,
                newStats.invoicedQty,
                newStats.invoicedQty - oldStats.invoicedQty,
                oldStats.pendingZeroRows,
                newStats.pendingZeroRows,
                newStats.pendingZeroRows - oldStats.pendingZeroRows,
                scale2(oldStats.refundAmount),
                scale2(newStats.refundAmount),
                scale2(newStats.refundAmount.subtract(oldStats.refundAmount)),
                addedOrders,
                removedOrders,
                settledPendingOrders,
                changedParentCount,
                topChanges
        );
    }

    private static List<ReturnOrderRecordRepository.RowSnapshot> toSnapshots(List<ReturnOrderRecord> rows) {
        if (rows == null || rows.isEmpty()) return List.of();
        List<ReturnOrderRecordRepository.RowSnapshot> out = new ArrayList<>(rows.size());
        for (ReturnOrderRecord r : rows) {
            if (r == null) continue;
            out.add(new ReturnOrderRecordRepository.RowSnapshot(
                    r.getBusinessKey(),
                    r.getParentSku(),
                    r.getQuantity(),
                    r.getCurrentStatus(),
                    r.getTotalRefundAmount()
            ));
        }
        return out;
    }

    private static Stats collectStats(List<ReturnOrderRecordRepository.RowSnapshot> rows) {
        Stats stats = new Stats();
        // Match ReturnQuerySupport.ACTIVE_RETURN_CTE: Walmart repeats the full line QTY and Refund Amount
        // on every scanned unit row for a multi-unit RMA line, so deduplicate by business_key (keeping latest row).
        Map<String, ReturnOrderRecordRepository.RowSnapshot> deduped = new java.util.LinkedHashMap<>();
        int anonIndex = 0;
        for (ReturnOrderRecordRepository.RowSnapshot r : rows) {
            if (r == null) continue;
            stats.rawRowCount++;
            String key = r.businessKey();
            String mapKey = (key != null && !key.isBlank()) ? key : ("__anon_" + (anonIndex++));
            deduped.put(mapKey, r);
        }

        for (Map.Entry<String, ReturnOrderRecordRepository.RowSnapshot> entry : deduped.entrySet()) {
            ReturnOrderRecordRepository.RowSnapshot r = entry.getValue();
            stats.rowCount++;
            BigDecimal qty = r.quantity() == null ? BigDecimal.ZERO : r.quantity();
            BigDecimal amt = r.totalRefundAmount() == null ? BigDecimal.ZERO : r.totalRefundAmount();
            boolean invoiced = INVOICED_STATUS.equalsIgnoreCase(r.currentStatus());
            int invoicedUnits = invoiced ? qty.setScale(0, RoundingMode.HALF_UP).intValue() : 0;
            boolean pendingZero = isZero(qty);

            stats.invoicedQty += invoicedUnits;
            if (pendingZero) stats.pendingZeroRows++;
            stats.refundAmount = stats.refundAmount.add(amt);

            String key = r.businessKey();
            if (key != null && !key.isBlank()) {
                stats.qtyByBusinessKey.put(key, qty);
            }

            String parent = normalizeParent(r.parentSku());
            ParentStats ps = stats.byParent.computeIfAbsent(parent, ignored -> new ParentStats());
            ps.invoicedQty += invoicedUnits;
            if (pendingZero) ps.pendingZeroRows++;
            ps.refundAmount = ps.refundAmount.add(amt);
        }
        return stats;
    }

    private static String normalizeParent(String raw) {
        if (raw == null || raw.isBlank()) return "未归属";
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean isZero(BigDecimal v) {
        return v == null || v.abs().compareTo(new BigDecimal("0.0001")) < 0;
    }

    private static BigDecimal scale2(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private static final class Stats {
        int rawRowCount;
        int rowCount;
        int invoicedQty;
        int pendingZeroRows;
        BigDecimal refundAmount = BigDecimal.ZERO;
        Map<String, BigDecimal> qtyByBusinessKey = new HashMap<>();
        Map<String, ParentStats> byParent = new HashMap<>();
    }

    private static final class ParentStats {
        static final ParentStats EMPTY = new ParentStats();
        int invoicedQty;
        int pendingZeroRows;
        BigDecimal refundAmount = BigDecimal.ZERO;
    }
}
