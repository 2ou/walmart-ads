package com.ai.walmartads.inventory.application;

import com.ai.walmartads.workspace.WorkspaceContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** In-process replenishment forecast client backed by {@link LocalForecastEngine}. */
@Component
public class StatsForecastClient {

    private final LocalForecastEngine forecastEngine;
    private volatile String lastFailureReason;
    private final ConcurrentMap<String, ForecastResult> lastSuccessful = new ConcurrentHashMap<>();

    @Autowired
    public StatsForecastClient(LocalForecastEngine forecastEngine) {
        this.forecastEngine = forecastEngine;
    }

    public StatsForecastClient(String ignoredBaseUrl) {
        this(new LocalForecastEngine());
    }

    public Map<String, ForecastResult> forecast(Map<String, List<Observation>> historyByParent, int horizon) {
        if (historyByParent.isEmpty()) {
            return Map.of();
        }
        try {
            Map<String, ForecastResult> result = forecastEngine.forecastAll(historyByParent, horizon);
            if (result.size() != historyByParent.size()) {
                throw new IllegalStateException("Forecast engine did not return every parent style");
            }
            lastFailureReason = null;
            long workspaceId = WorkspaceContext.requireId();
            result.forEach((parentSku, forecast) -> {
                if (forecast.model() != null && !forecast.model().contains("SERVICE_FALLBACK")) {
                    lastSuccessful.put(cacheKey(workspaceId, parentSku), forecast);
                }
            });
            return result;
        } catch (RuntimeException exception) {
            lastFailureReason = exception.getClass().getSimpleName() + ": " + conciseMessage(exception.getMessage());
            Map<String, ForecastResult> fallback = new LinkedHashMap<>();
            long workspaceId = WorkspaceContext.requireId();
            historyByParent.forEach((parentSku, history) -> {
                ForecastResult previous = lastSuccessful.get(cacheKey(workspaceId, parentSku));
                fallback.put(
                        parentSku,
                        previous != null && previous.p50().size() >= horizon && previous.p90().size() >= horizon
                                ? new ForecastResult(
                                        previous.p50(), previous.p90(), "PREVIOUS_SUCCESSFUL_" + previous.model(),
                                        previous.confidence(), previous.modelSelected(),
                                        previous.modelWmape(), previous.baselineWmape()
                                )
                                : baseline(history, horizon, "BASELINE_SERVICE_FALLBACK", "LOW")
                );
            });
            return fallback;
        }
    }

    public static ForecastResult baseline(List<Observation> history, int horizon, String model, String confidence) {
        List<Double> observed = history.stream()
                .map(Observation::y)
                .filter(value -> value != null)
                .toList();
        int fromIndex = Math.max(0, observed.size() - 28);
        double mean = observed.subList(fromIndex, observed.size()).stream().mapToDouble(Double::doubleValue).average().orElse(0);
        List<Double> p50 = new ArrayList<>(horizon);
        List<Double> p90 = new ArrayList<>(horizon);
        for (int index = 0; index < horizon; index++) {
            p50.add(round(mean));
            p90.add(round(mean + 1.2816 * Math.sqrt(Math.max(mean, 1))));
        }
        return new ForecastResult(p50, p90, model, confidence, false, null, null);
    }

    public String lastFailureReason() {
        return lastFailureReason;
    }

    private static String cacheKey(long workspaceId, String parentSku) {
        return workspaceId + "\u0000" + parentSku;
    }

    private static double round(double value) {
        return Math.round(Math.max(0, value) * 10000d) / 10000d;
    }

    private static String conciseMessage(String message) {
        if (message == null || message.isBlank()) {
            return "no detail";
        }
        String normalized = message.replaceAll("\\s+", " ");
        return normalized.length() <= 240 ? normalized : normalized.substring(0, 240) + "...";
    }

    public record Observation(LocalDate ds, Double y) {
    }

    public record ForecastResult(
            List<Double> p50,
            List<Double> p90,
            String model,
            String confidence,
            boolean modelSelected,
            Double modelWmape,
            Double baselineWmape
    ) {
    }
}
