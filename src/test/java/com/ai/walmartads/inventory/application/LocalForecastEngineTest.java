package com.ai.walmartads.inventory.application;

import com.ai.walmartads.workspace.WorkspaceContext;
import com.ai.walmartads.workspace.WorkspacePrincipal;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LocalForecastEngineTest {

    private final LocalForecastEngine engine = new LocalForecastEngine(0.05, 0.5, 2.0, 60, 1.3);

    @Test
    void emptyAndNoSaleReturnBaselineLow() {
        var empty = engine.forecastOne("SKU-EMPTY", List.of(), 30);
        assertThat(empty.model()).isEqualTo("BASELINE_RECENT_28");
        assertThat(empty.confidence()).isEqualTo("LOW");
        assertThat(empty.p50()).hasSize(30).containsOnly(0.0);

        List<StatsForecastClient.Observation> zeros = dailySeries(LocalDate.of(2026, 9, 1), 90, i -> 0.0);
        var noSale = engine.forecastOne("SKU-ZERO", zeros, 30);
        assertThat(noSale.model()).isEqualTo("BASELINE_RECENT_28");
        assertThat(noSale.confidence()).isEqualTo("LOW");
        assertThat(noSale.p50()).hasSize(30).containsOnly(0.0);
    }

    @Test
    void coldStartUsesWeighted14WithCappedRamp() {
        List<StatsForecastClient.Observation> history = new ArrayList<>();
        // 30 pre-launch zeros + 35 active days (< 60 days since first sale)
        LocalDate start = LocalDate.of(2026, 9, 1);
        for (int i = 0; i < 30; i++) {
            history.add(new StatsForecastClient.Observation(start.plusDays(i), 0.0));
        }
        for (int i = 0; i < 35; i++) {
            double y = i < 28 ? 4.0 : 12.0; // sharp recent jump to trigger ramp cap 1.3x
            history.add(new StatsForecastClient.Observation(start.plusDays(30 + i), y));
        }

        var result = engine.forecastOne("SKU-COLD", history, 60);
        assertThat(result.model()).isEqualTo("COLD_START_WEIGHTED_14");
        assertThat(result.confidence()).isEqualTo("MEDIUM");
        assertThat(result.modelSelected()).isFalse();
        assertThat(result.p50()).hasSize(60);
        assertThat(result.p50().get(59)).isGreaterThan(result.p50().get(0));
        assertThat(result.p50().get(59) / result.p50().get(0)).isCloseTo(1.3, org.assertj.core.data.Offset.offset(0.02));
    }

    @Test
    void thinSampleAfterFirstSaleFallsBackToBaseline28() {
        List<StatsForecastClient.Observation> history = new ArrayList<>();
        LocalDate start = LocalDate.of(2026, 8, 1);
        history.add(new StatsForecastClient.Observation(start, 2.0));
        for (int i = 1; i < 70; i++) {
            Double y = i >= 50 ? 5.0 : null; // age=70 (>=60), but active non-null days = 21 (<28)
            history.add(new StatsForecastClient.Observation(start.plusDays(i), y));
        }

        var result = engine.forecastOne("SKU-THIN", history, 30);
        assertThat(result.model()).isEqualTo("BASELINE_RECENT_28");
        assertThat(result.confidence()).isEqualTo("LOW");
        assertThat(result.p50()).hasSize(30).containsOnly(4.8571);
    }

    @Test
    void highErrorSeriesIsBlockedByWmapeGate() {
        // Chaotic alternating zeros and spikes so holdout WMAPE exceeds 0.5
        List<StatsForecastClient.Observation> history = dailySeries(
                LocalDate.of(2026, 5, 1),
                120,
                i -> (i % 4 == 0) ? 40.0 : 0.0
        );

        var result = engine.forecastOne("SKU-NOISY", history, 30);
        assertThat(result.model()).isEqualTo("BASELINE_WMAPE_REVIEW");
        assertThat(result.confidence()).isEqualTo("LOW");
        assertThat(result.modelSelected()).isFalse();
        assertThat(result.modelWmape()).isGreaterThan(0.5);
    }

    @Test
    void weeklySeasonalSeriesSelectsAutoEts() {
        // Clean 7-day cycle with steady level so AutoETS fits holdout accurately
        double[] weekPattern = {18.0, 22.0, 12.0, 10.0, 11.0, 14.0, 16.0};
        List<StatsForecastClient.Observation> history = dailySeries(
                LocalDate.of(2026, 5, 2), // Saturday
                140,
                i -> weekPattern[i % 7]
        );

        var result = engine.forecastOne("SKU-SEASONAL", history, 30);
        assertThat(result.model()).isEqualTo("STATSFORECAST_AUTO_ETS");
        assertThat(result.confidence()).isEqualTo("HIGH");
        assertThat(result.modelSelected()).isTrue();
        assertThat(result.modelWmape()).isLessThan(0.1);
        assertThat(result.p50()).hasSize(30);
        assertThat(result.p90()).hasSize(30);
        for (int i = 0; i < 30; i++) {
            assertThat(result.p90().get(i)).isGreaterThanOrEqualTo(result.p50().get(i));
        }
    }

    @Test
    void steepExtrapolationIsClampedByGuardrailA() {
        // Steady smooth growth triggers AAN/AAA trend extrapolation above 2x recent 28d level if unchecked
        List<StatsForecastClient.Observation> history = dailySeries(
                LocalDate.of(2026, 5, 2),
                120,
                i -> 10.0 + i * 0.5
        );

        var result = engine.forecastOne("SKU-TREND", history, 180);
        assertThat(result.modelSelected()).isTrue();
        assertThat(result.model()).isEqualTo("STATSFORECAST_AUTO_ETS_CAPPED");
        double recent28Mean = history.subList(history.size() - 28, history.size()).stream()
                .mapToDouble(StatsForecastClient.Observation::y).average().orElseThrow();
        double ceiling = Math.round(recent28Mean * 2.0 * 10_000d) / 10_000d;
        assertThat(result.p50()).allSatisfy(v -> assertThat(v).isLessThanOrEqualTo(ceiling + 0.0001));
    }

    @Test
    void statsForecastClientRunsInProcessWithoutHttp() {
        var client = new StatsForecastClient(engine);
        double[] weekPattern = {12.0, 15.0, 9.0, 8.0, 9.0, 11.0, 13.0};
        List<StatsForecastClient.Observation> history = dailySeries(
                LocalDate.of(2026, 5, 2),
                120,
                i -> weekPattern[i % 7]
        );

        WorkspaceContext.runAs(new WorkspacePrincipal(1L, "pnk", "ACTIVE", "1", "PNK", "PNK", true, 1L), () -> {
            Map<String, StatsForecastClient.ForecastResult> response = client.forecast(Map.of("PNK-TEST", history), 60);
            assertThat(client.lastFailureReason()).isNull();
            assertThat(response).containsKey("PNK-TEST");
            assertThat(response.get("PNK-TEST").p50()).hasSize(60);
            assertThat(response.get("PNK-TEST").p90()).hasSize(60);
        });
    }

    private static List<StatsForecastClient.Observation> dailySeries(
            LocalDate start,
            int days,
            java.util.function.IntToDoubleFunction valueFn
    ) {
        List<StatsForecastClient.Observation> list = new ArrayList<>(days);
        for (int i = 0; i < days; i++) {
            list.add(new StatsForecastClient.Observation(start.plusDays(i), valueFn.applyAsDouble(i)));
        }
        return list;
    }
}
