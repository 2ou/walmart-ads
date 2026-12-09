package com.ai.walmartads.importing.application;

import com.ai.walmartads.importing.domain.ImportFile;
import com.ai.walmartads.importing.domain.ReturnOrderRecord;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ReturnImportSummaryTest {

    @Test
    void summarizesNewMonthImport() {
        LocalDate month = LocalDate.of(2026, 11, 1);
        List<ReturnOrderRecord> rows = List.of(
                record("k1", "PNK1001", "2", "36.00"),
                record("k2", "PNK1001", "0", "0.00"),
                record("k3", "PNK1002", "1", "19.50")
        );

        ReturnImportSummary summary = ReturnImportSummary.summarize(month, null, List.of(), rows, false);

        assertThat(summary.reportMonth()).isEqualTo("2026-11");
        assertThat(summary.mode()).isEqualTo(ReturnImportSummary.MODE_NEW);
        assertThat(summary.oldRowCount()).isEqualTo(0);
        assertThat(summary.newRowCount()).isEqualTo(3);
        assertThat(summary.newInvoicedQty()).isEqualTo(3);
        assertThat(summary.invoicedQtyDelta()).isEqualTo(3);
        assertThat(summary.newPendingZeroRows()).isEqualTo(1);
        assertThat(summary.newRefundAmount()).isEqualByComparingTo("55.50");
        assertThat(summary.addedOrders()).isEqualTo(3);
        assertThat(summary.changedParentCount()).isEqualTo(2);
        assertThat(summary.topParentChanges().getFirst().parentSku()).isEqualTo("PNK1001");
        assertThat(summary.topParentChanges().getFirst().newQty()).isEqualTo(2);
    }

    @Test
    void summarizesUpdatedMonthSettlingPendingZeroQtyRowsAndParentDeltas() {
        LocalDate month = LocalDate.of(2026, 10, 1);
        LocalDateTime prevAt = LocalDateTime.of(2026, 11, 2, 11, 40, 0);
        List<ReturnOrderRecord> oldRows = List.of(
                record("k1", "PNK1001", "1", "18.00"),
                record("k2", "PNK1001", "0", "0.00"),  // pending in-transit -> settles to qty 1
                record("k3", "PNK1002", "0", "0.00")   // cancelled / dropped in latest export
        );
        List<ReturnOrderRecord> newRows = List.of(
                record("k1", "PNK1001", "1", "18.00"),
                record("k2", "PNK1001", "1", "18.00"),
                record("k4", "PNK1003", "2", "40.00")  // newly added return
        );

        ReturnImportSummary summary = ReturnImportSummary.summarize(month, prevAt, oldRows, newRows, false);

        assertThat(summary.mode()).isEqualTo(ReturnImportSummary.MODE_UPDATED);
        assertThat(summary.previousImportedAt()).isEqualTo(prevAt.toString());
        assertThat(summary.oldRowCount()).isEqualTo(3);
        assertThat(summary.newRowCount()).isEqualTo(3);
        assertThat(summary.oldInvoicedQty()).isEqualTo(1);
        assertThat(summary.newInvoicedQty()).isEqualTo(4);
        assertThat(summary.invoicedQtyDelta()).isEqualTo(3);
        assertThat(summary.oldPendingZeroRows()).isEqualTo(2);
        assertThat(summary.newPendingZeroRows()).isEqualTo(0);
        assertThat(summary.pendingZeroRowsDelta()).isEqualTo(-2);
        assertThat(summary.addedOrders()).isEqualTo(1);
        assertThat(summary.removedOrders()).isEqualTo(1);
        assertThat(summary.settledPendingOrders()).isEqualTo(1);
        assertThat(summary.refundAmountDelta()).isEqualByComparingTo("58.00");
        assertThat(summary.changedParentCount()).isEqualTo(3);
        assertThat(summary.topParentChanges().get(0).parentSku()).isEqualTo("PNK1003");
        assertThat(summary.topParentChanges().get(0).deltaQty()).isEqualTo(2);
        assertThat(summary.topParentChanges().get(1).parentSku()).isEqualTo("PNK1001");
        assertThat(summary.topParentChanges().get(1).deltaQty()).isEqualTo(1);
    }

    @Test
    void summarizesUnchangedSkippedMonth() {
        LocalDate month = LocalDate.of(2026, 9, 1);
        LocalDateTime prevAt = LocalDateTime.of(2026, 12, 2, 14, 30, 0);
        List<ReturnOrderRecord> rows = List.of(record("k1", "PNK1001", "2", "36.00"));

        ReturnImportSummary summary = ReturnImportSummary.summarize(month, prevAt, rows, rows, true);

        assertThat(summary.mode()).isEqualTo(ReturnImportSummary.MODE_UNCHANGED);
        assertThat(summary.invoicedQtyDelta()).isEqualTo(0);
        assertThat(summary.newInvoicedQty()).isEqualTo(2);
        assertThat(summary.topParentChanges()).isEmpty();
    }

    @Test
    void deduplicatesMultiUnitRepeatedRowsByBusinessKeyMatchingReturnAnalytics() {
        // Walmart emits 5 rows for a single 5-unit RMA line, repeating qty=5 and refund=56.07 on every row.
        LocalDate month = LocalDate.of(2026, 8, 1);
        List<ReturnOrderRecord> rows = List.of(
                record("same-rma-line", "PNK368006", "5", "56.07"),
                record("same-rma-line", "PNK368006", "5", "56.07"),
                record("same-rma-line", "PNK368006", "5", "56.07"),
                record("same-rma-line", "PNK368006", "5", "56.07"),
                record("same-rma-line", "PNK368006", "5", "56.07"),
                record("other-line", "PNK1001", "1", "15.00")
        );

        ReturnImportSummary summary = ReturnImportSummary.summarize(month, null, List.of(), rows, false);

        assertThat(summary.newRowCount()).isEqualTo(2);
        assertThat(summary.newInvoicedQty()).isEqualTo(6);
        assertThat(summary.newRefundAmount()).isEqualByComparingTo("71.07");
        assertThat(summary.topParentChanges().getFirst().parentSku()).isEqualTo("PNK368006");
        assertThat(summary.topParentChanges().getFirst().newQty()).isEqualTo(5);
    }

    private static ReturnOrderRecord record(String key, String parentSku, String qty, String refundAmount) {
        return new ReturnOrderRecord(
                mock(ImportFile.class),
                2,
                key,
                LocalDate.of(2026, 10, 1),
                LocalDateTime.of(2026, 10, 15, 10, 0),
                LocalDateTime.of(2026, 10, 20, 10, 0),
                parentSku + "-XL-WFS",
                parentSku,
                Map.of(
                        "CUSTOMERORDERID", "ORD-" + key,
                        "RMANUMBER", "RMA-" + key,
                        "SELLERSKU", parentSku + "-XL-WFS",
                        "QTYRETURNED", qty,
                        "RETURNINVOICESTATUS", "RETURN_INVOICED",
                        "REFUNDAMOUNT", refundAmount
                ),
                "{}"
        );
    }
}
