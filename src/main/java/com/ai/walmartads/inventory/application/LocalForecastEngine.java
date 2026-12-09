package com.ai.walmartads.inventory.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * In-process replenishment demand forecast engine.
 *
 * <p>Implements the four protection guardrails (A: 2.0x recent-level ceiling,
 * C: post-launch sample profile, D: holdout WMAPE error gate, E: cold-start
 * weighted 14-day path) together with a native Java 7-day seasonal additive
 * AutoETS selector so replenishment runs entirely inside the 8081 JVM.
 */
@Component
public class LocalForecastEngine {

    private static final Logger log = LoggerFactory.getLogger(LocalForecastEngine.class);

    private static final int MAX_HISTORY_DAYS = 365;
    private static final int SEASON_LENGTH = 7;
    private static final int COLD_START_WINDOW = 14;
    private static final double Z_80 = 1.281551565545;
    private static final double POISSON_Z_80 = 1.2816;

    private final double etsSelectionTolerance;
    private final double modelWmapeLimit;
    private final double guardrailMultiple;
    private final int coldStartDays;
    private final double coldStartRamp;

    public LocalForecastEngine() {
        this(
                envDouble("FORECAST_ETS_TOLERANCE", 0.05),
                envDouble("FORECAST_WMAPE_LIMIT", 0.5),
                envDouble("FORECAST_GUARDRAIL_MULTIPLE", 2.0),
                envInt("FORECAST_COLD_START_DAYS", 60),
                envDouble("FORECAST_COLD_START_RAMP", 1.3)
        );
    }

    LocalForecastEngine(
            double etsSelectionTolerance,
            double modelWmapeLimit,
            double guardrailMultiple,
            int coldStartDays,
            double coldStartRamp
    ) {
        this.etsSelectionTolerance = etsSelectionTolerance;
        this.modelWmapeLimit = modelWmapeLimit;
        this.guardrailMultiple = guardrailMultiple;
        this.coldStartDays = coldStartDays;
        this.coldStartRamp = coldStartRamp;
        log.info(
                "config | guardrail_multiple={} wmape_limit={} cold_start_days={} cold_start_ramp={} ets_tolerance={}",
                format2(guardrailMultiple),
                format2(modelWmapeLimit),
                coldStartDays,
                format2(coldStartRamp),
                format2(etsSelectionTolerance)
        );
    }

    public Map<String, StatsForecastClient.ForecastResult> forecastAll(
            Map<String, List<StatsForecastClient.Observation>> historyByParent,
            int horizon
    ) {
        Map<String, StatsForecastClient.ForecastResult> results = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, List<StatsForecastClient.Observation>> entry : historyByParent.entrySet()) {
            results.put(entry.getKey(), forecastOne(entry.getKey(), entry.getValue(), horizon));
        }
        return results;
    }

    public StatsForecastClient.ForecastResult forecastOne(
            String uniqueId,
            List<StatsForecastClient.Observation> rawHistory,
            int horizon
    ) {
        if (rawHistory == null || rawHistory.isEmpty()) {
            return StatsForecastClient.baseline(List.of(), horizon, "BASELINE_RECENT_28", "LOW");
        }

        List<StatsForecastClient.Observation> sorted = rawHistory.stream()
                .sorted(Comparator.comparing(StatsForecastClient.Observation::ds))
                .toList();
        List<StatsForecastClient.Observation> history = sorted.size() > MAX_HISTORY_DAYS
                ? sorted.subList(sorted.size() - MAX_HISTORY_DAYS, sorted.size())
                : sorted;

        Integer firstSale = firstSellingIndex(history);
        SampleProfile profile = sampleProfile(history, firstSale);
        List<Double> baseline = baselineDaily(history, horizon);
        List<Double> baselineP90 = upperQuantile(baseline);

        if (firstSale == null) {
            return decide(
                    uniqueId, baseline, baselineP90, "BASELINE_RECENT_28", "LOW",
                    null, null, false, "no_sale active=" + profile.activeDays()
            );
        }

        int age = history.size() - firstSale;
        if (age < coldStartDays) {
            ColdStartResult coldStart = coldStartDaily(history, horizon);
            return decide(
                    uniqueId, coldStart.p50(), upperQuantile(coldStart.p50()),
                    "COLD_START_WEIGHTED_14", profile.confidence(),
                    null, null, false,
                    String.format(Locale.US, "cold_start age=%dd ramp=%.2f active=%d selling=%d",
                            age, coldStart.ramp(), profile.activeDays(), profile.sellingDays())
            );
        }

        if (profile.activeDays() < 28) {
            return decide(
                    uniqueId, baseline, baselineP90, "BASELINE_RECENT_28", profile.confidence(),
                    null, null, false,
                    "thin_sample active=" + profile.activeDays() + " age=" + age + "d"
            );
        }

        int holdout = Math.min(28, Math.max(7, history.size() / 5));
        List<StatsForecastClient.Observation> train = history.subList(0, history.size() - holdout);
        List<Double> actual = new ArrayList<>();
        for (StatsForecastClient.Observation obs : history.subList(history.size() - holdout, history.size())) {
            if (obs.y() != null) {
                actual.add(obs.y());
            }
        }

        try {
            int evalHorizon = Math.max(horizon, holdout);
            double[] series = buildModelSeries(train);
            EtsForecast combined = autoEtsDaily(series, evalHorizon);
            List<Double> modelP50 = combined.mean().subList(0, horizon);
            List<Double> modelP90 = combined.upper().subList(0, horizon);
            List<Double> backtestP50 = combined.mean().subList(0, holdout);

            Double modelWmape = wmape(actual, backtestP50.subList(0, Math.min(actual.size(), backtestP50.size())));
            Double baselineWmape = wmape(actual, baselineDaily(train, actual.size()));

            boolean selected = modelWmape != null && (
                    baselineWmape == null || modelWmape <= baselineWmape * (1.0 + etsSelectionTolerance)
            );
            if (selected && modelWmape > modelWmapeLimit) {
                return decide(
                        uniqueId, baseline, baselineP90, "BASELINE_WMAPE_REVIEW", "LOW",
                        modelWmape, baselineWmape, false,
                        String.format(Locale.US, "wmape_gate mW=%.3f bW=%s limit=%.2f",
                                modelWmape, baselineWmape == null ? "nan" : String.format(Locale.US, "%.3f", baselineWmape),
                                modelWmapeLimit)
                );
            }
            if (!selected) {
                return decide(
                        uniqueId, baseline, baselineP90, "BASELINE_RECENT_28", profile.confidence(),
                        modelWmape, baselineWmape, false,
                        String.format(Locale.US, "ets_rejected mW=%s bW=%s",
                                modelWmape == null ? "nan" : String.format(Locale.US, "%.3f", modelWmape),
                                baselineWmape == null ? "nan" : String.format(Locale.US, "%.3f", baselineWmape))
                );
            }

            double level = observedLevel(history, 28);
            if (level <= 0) {
                level = observedLevel(history, 90);
            }
            if (level <= 0) {
                level = observedLevel(history, MAX_HISTORY_DAYS);
            }
            GuardrailResult guarded = applyGuardrail(modelP50, modelP90, level);
            String modelName = guarded.capped() ? "STATSFORECAST_AUTO_ETS_CAPPED" : "STATSFORECAST_AUTO_ETS";
            return decide(
                    uniqueId, guarded.p50(), guarded.p90(), modelName, profile.confidence(),
                    modelWmape, baselineWmape, true,
                    String.format(Locale.US, "ets_ok mW=%.3f bW=%s level28=%.2f cap=%.2f capped=%s",
                            modelWmape,
                            baselineWmape == null ? "nan" : String.format(Locale.US, "%.3f", baselineWmape),
                            level, level * guardrailMultiple, guarded.capped())
            );
        } catch (RuntimeException error) {
            log.warn("Forecast engine fallback for {}: {}", uniqueId, error.getMessage());
            return decide(
                    uniqueId, baseline, baselineP90, "BASELINE_SERVICE_FALLBACK", "LOW",
                    null, null, false, "model_exception"
            );
        }
    }

    private static StatsForecastClient.ForecastResult decide(
            String uniqueId,
            List<Double> p50,
            List<Double> p90,
            String model,
            String confidence,
            Double modelWmape,
            Double baselineWmape,
            boolean selected,
            String note
    ) {
        double p50Sum = p50.stream().mapToDouble(Double::doubleValue).sum();
        double p90Sum = p90.stream().mapToDouble(Double::doubleValue).sum();
        log.info(
                "forecast {} | {} | model={} conf={} | mW={} bW={} | p50={} p90={}",
                uniqueId,
                note,
                model,
                confidence,
                modelWmape == null ? "nan" : String.format(Locale.US, "%.4f", modelWmape),
                baselineWmape == null ? "nan" : String.format(Locale.US, "%.4f", baselineWmape),
                Math.round(p50Sum * 10.0) / 10.0,
                Math.round(p90Sum * 10.0) / 10.0
        );
        return new StatsForecastClient.ForecastResult(
                List.copyOf(p50),
                List.copyOf(p90),
                model,
                confidence,
                selected,
                modelWmape,
                baselineWmape
        );
    }

    private static Integer firstSellingIndex(List<StatsForecastClient.Observation> history) {
        for (int index = 0; index < history.size(); index++) {
            Double y = history.get(index).y();
            if (y != null && y > 0) {
                return index;
            }
        }
        return null;
    }

    private static SampleProfile sampleProfile(List<StatsForecastClient.Observation> history, Integer firstSale) {
        if (firstSale == null) {
            return new SampleProfile("LOW", 0, 0);
        }
        int activeDays = 0;
        int sellingDays = 0;
        for (int index = firstSale; index < history.size(); index++) {
            Double y = history.get(index).y();
            if (y != null) {
                activeDays++;
                if (y > 0) {
                    sellingDays++;
                }
            }
        }
        if (activeDays >= 90 && sellingDays >= 30) {
            return new SampleProfile("HIGH", activeDays, sellingDays);
        }
        if (activeDays >= 28) {
            return new SampleProfile("MEDIUM", activeDays, sellingDays);
        }
        return new SampleProfile("LOW", activeDays, sellingDays);
    }

    private static double observedLevel(List<StatsForecastClient.Observation> history, int window) {
        int start = Math.max(0, history.size() - window);
        double sum = 0.0;
        int count = 0;
        for (int index = start; index < history.size(); index++) {
            Double y = history.get(index).y();
            if (y != null) {
                sum += y;
                count++;
            }
        }
        return count == 0 ? 0.0 : sum / count;
    }

    private GuardrailResult applyGuardrail(List<Double> p50, List<Double> p90, double level) {
        double ceiling = level * guardrailMultiple;
        if (ceiling <= 0) {
            return new GuardrailResult(p50, p90, false);
        }
        boolean capped = p50.stream().anyMatch(v -> v > ceiling) || p90.stream().anyMatch(v -> v > ceiling);
        if (!capped) {
            return new GuardrailResult(p50, p90, false);
        }
        List<Double> clampedP50 = new ArrayList<>(p50.size());
        List<Double> clampedP90 = new ArrayList<>(p90.size());
        for (int index = 0; index < p50.size(); index++) {
            double c50 = round4(Math.max(0.0, Math.min(p50.get(index), ceiling)));
            clampedP50.add(c50);
            double floorValue = c50 + POISSON_Z_80 * Math.sqrt(Math.max(c50, 1.0));
            double c90 = Math.max(0.0, Math.max(Math.min(p90.get(index), ceiling), floorValue));
            clampedP90.add(round4(c90));
        }
        return new GuardrailResult(clampedP50, clampedP90, true);
    }

    private ColdStartResult coldStartDaily(List<StatsForecastClient.Observation> history, int horizon) {
        int start = Math.max(0, history.size() - COLD_START_WINDOW);
        List<Double> recent = new ArrayList<>();
        for (int index = start; index < history.size(); index++) {
            Double y = history.get(index).y();
            if (y != null) {
                recent.add(y);
            }
        }
        if (recent.isEmpty()) {
            return new ColdStartResult(zeroes(horizon), 1.0);
        }
        double weightedSum = 0.0;
        double weightTotal = 0.0;
        for (int index = 0; index < recent.size(); index++) {
            double weight = index + 1.0;
            weightedSum += recent.get(index) * weight;
            weightTotal += weight;
        }
        double base = weightedSum / weightTotal;
        double ramp = 1.0;
        if (recent.size() > 7) {
            int split = recent.size() - 7;
            double lastMean = meanSlice(recent, split, recent.size());
            double priorMean = meanSlice(recent, Math.max(0, recent.size() - 14), split);
            if (priorMean > 0) {
                ramp = Math.min(coldStartRamp, Math.max(1.0, lastMean / priorMean));
            } else if (lastMean > 0) {
                ramp = coldStartRamp;
            }
        }
        int span = Math.max(1, horizon - 1);
        List<Double> levels = new ArrayList<>(horizon);
        for (int index = 0; index < horizon; index++) {
            levels.add(round4(Math.max(0.0, base * (1.0 + (ramp - 1.0) * index / span))));
        }
        return new ColdStartResult(levels, ramp);
    }

    static double[] buildModelSeries(List<StatsForecastClient.Observation> history) {
        LocalDate start = history.get(0).ds();
        LocalDate end = history.get(history.size() - 1).ds();
        Map<LocalDate, Double> supplied = new HashMap<>();
        for (StatsForecastClient.Observation item : history) {
            supplied.put(item.ds(), item.y());
        }
        // Anchor index 0 to Saturday so weekly seasonality aligns with Sat-Fri promo weeks.
        int lead = Math.floorMod((start.getDayOfWeek().getValue() - 1) - 5, 7);
        double leadValue = 0.0;
        for (StatsForecastClient.Observation item : history) {
            if (item.y() != null) {
                leadValue = Math.max(0.0, item.y());
                break;
            }
        }
        List<Double> values = new ArrayList<>();
        LocalDate cursor = start.minusDays(lead);
        double lastObserved = leadValue;
        while (!cursor.isAfter(end)) {
            double value;
            if (cursor.isBefore(start)) {
                value = leadValue;
            } else {
                Double observed = supplied.get(cursor);
                if (observed == null) {
                    value = lastObserved;
                } else {
                    value = Math.max(0.0, observed);
                    lastObserved = value;
                }
            }
            values.add(Math.max(0.0, value));
            cursor = cursor.plusDays(1);
        }
        double[] result = new double[values.size()];
        for (int index = 0; index < values.size(); index++) {
            result[index] = values.get(index);
        }
        return result;
    }

    static EtsForecast autoEtsDaily(double[] y, int horizon) {
        int n = y.length;
        if (n < 3) {
            double avg = Arrays.stream(y).average().orElse(0.0);
            List<Double> mean = new ArrayList<>(horizon);
            for (int i = 0; i < horizon; i++) {
                mean.add(round4(Math.max(0.0, avg)));
            }
            return new EtsForecast(mean, upperQuantile(mean));
        }

        List<EtsModelSpec> candidates = new ArrayList<>();
        candidates.add(new EtsModelSpec(false, false, false)); // ANN
        candidates.add(new EtsModelSpec(true, false, false));  // AAN
        candidates.add(new EtsModelSpec(true, true, false));   // AAdN
        if (n >= SEASON_LENGTH * 2) {
            candidates.add(new EtsModelSpec(false, false, true)); // ANA
            candidates.add(new EtsModelSpec(true, false, true));  // AAA
            candidates.add(new EtsModelSpec(true, true, true));   // AAdA
        }

        FittedEts best = null;
        for (EtsModelSpec spec : candidates) {
            FittedEts candidate = fitSpec(y, spec);
            if (candidate != null && (best == null || candidate.aicc() < best.aicc())) {
                best = candidate;
            }
        }
        if (best == null) {
            double avg = Arrays.stream(y).average().orElse(0.0);
            List<Double> mean = new ArrayList<>(horizon);
            for (int i = 0; i < horizon; i++) {
                mean.add(round4(Math.max(0.0, avg)));
            }
            return new EtsForecast(mean, upperQuantile(mean));
        }
        return forecastFromFit(best, n, horizon);
    }

    private static FittedEts fitSpec(double[] y, EtsModelSpec spec) {
        int n = y.length;
        InitState init = estimateInitialState(y, spec);
        int numParams = spec.parameterCount(SEASON_LENGTH);

        double bestAlpha = 0.2;
        double bestBeta = spec.hasTrend() ? 0.05 : 0.0;
        double bestGamma = spec.hasSeason() ? 0.05 : 0.0;
        double bestPhi = spec.damped() ? 0.92 : (spec.hasTrend() ? 1.0 : 0.0);

        double[] alphaGrid = {0.05, 0.15, 0.3, 0.5, 0.75};
        double[] betaGrid = spec.hasTrend() ? new double[]{0.01, 0.05, 0.15, 0.3} : new double[]{0.0};
        double[] gammaGrid = spec.hasSeason() ? new double[]{0.01, 0.08, 0.2, 0.4} : new double[]{0.0};
        double[] phiGrid = spec.damped() ? new double[]{0.82, 0.90, 0.96} : new double[]{spec.hasTrend() ? 1.0 : 0.0};

        double bestSse = Double.POSITIVE_INFINITY;
        for (double a : alphaGrid) {
            for (double b : betaGrid) {
                if (spec.hasTrend() && b > a) {
                    continue;
                }
                for (double g : gammaGrid) {
                    if (spec.hasSeason() && g > 1.0 - a) {
                        continue;
                    }
                    for (double p : phiGrid) {
                        double sse = evaluateSse(y, spec, init, a, b, g, p);
                        if (sse < bestSse) {
                            bestSse = sse;
                            bestAlpha = a;
                            bestBeta = b;
                            bestGamma = g;
                            bestPhi = p;
                        }
                    }
                }
            }
        }

        // Coordinate refinement around the best grid point.
        double step = 0.08;
        for (int round = 0; round < 5; round++) {
            boolean improved = true;
            while (improved) {
                improved = false;
                for (double da : new double[]{-step, step}) {
                    double na = clamp(bestAlpha + da, 0.001, 0.99);
                    if (spec.hasTrend() && bestBeta > na) {
                        continue;
                    }
                    if (spec.hasSeason() && bestGamma > 1.0 - na) {
                        continue;
                    }
                    double sse = evaluateSse(y, spec, init, na, bestBeta, bestGamma, bestPhi);
                    if (sse + 1e-9 < bestSse) {
                        bestSse = sse;
                        bestAlpha = na;
                        improved = true;
                    }
                }
                if (spec.hasTrend()) {
                    for (double db : new double[]{-step, step}) {
                        double nb = clamp(bestBeta + db, 0.0001, Math.min(0.99, bestAlpha));
                        double sse = evaluateSse(y, spec, init, bestAlpha, nb, bestGamma, bestPhi);
                        if (sse + 1e-9 < bestSse) {
                            bestSse = sse;
                            bestBeta = nb;
                            improved = true;
                        }
                    }
                }
                if (spec.hasSeason()) {
                    for (double dg : new double[]{-step, step}) {
                        double ng = clamp(bestGamma + dg, 0.0001, Math.min(0.99, 1.0 - bestAlpha));
                        double sse = evaluateSse(y, spec, init, bestAlpha, bestBeta, ng, bestPhi);
                        if (sse + 1e-9 < bestSse) {
                            bestSse = sse;
                            bestGamma = ng;
                            improved = true;
                        }
                    }
                }
                if (spec.damped()) {
                    for (double dp : new double[]{-step * 0.5, step * 0.5}) {
                        double np = clamp(bestPhi + dp, 0.80, 0.98);
                        double sse = evaluateSse(y, spec, init, bestAlpha, bestBeta, bestGamma, np);
                        if (sse + 1e-9 < bestSse) {
                            bestSse = sse;
                            bestPhi = np;
                            improved = true;
                        }
                    }
                }
            }
            step *= 0.5;
        }

        if (!Double.isFinite(bestSse)) {
            return null;
        }

        FinalState finalState = runFilter(y, spec, init, bestAlpha, bestBeta, bestGamma, bestPhi);
        double safeSse = Math.max(finalState.sse(), 1e-12);
        double aic = n * Math.log(safeSse / n) + 2.0 * numParams;
        double aicc = n - numParams - 1 > 0
                ? aic + (2.0 * numParams * (numParams + 1.0)) / (n - numParams - 1.0)
                : aic + 1e6;
        double sigma2 = safeSse / Math.max(1, n - numParams);
        return new FittedEts(spec, bestAlpha, bestBeta, bestGamma, bestPhi, finalState.l(), finalState.b(), finalState.seasons(), sigma2, aicc);
    }

    private static InitState estimateInitialState(double[] y, EtsModelSpec spec) {
        int n = y.length;
        double[] seasons = new double[SEASON_LENGTH];
        double[] working = y;
        if (spec.hasSeason()) {
            int fullWeeks = n / SEASON_LENGTH;
            double[] weekMeans = new double[fullWeeks];
            for (int w = 0; w < fullWeeks; w++) {
                double sum = 0.0;
                for (int d = 0; d < SEASON_LENGTH; d++) {
                    sum += y[w * SEASON_LENGTH + d];
                }
                weekMeans[w] = sum / SEASON_LENGTH;
            }
            double[] sumByDay = new double[SEASON_LENGTH];
            for (int w = 0; w < fullWeeks; w++) {
                for (int d = 0; d < SEASON_LENGTH; d++) {
                    sumByDay[d] += y[w * SEASON_LENGTH + d] - weekMeans[w];
                }
            }
            double meanOffset = 0.0;
            for (int d = 0; d < SEASON_LENGTH; d++) {
                seasons[d] = sumByDay[d] / fullWeeks;
                meanOffset += seasons[d];
            }
            meanOffset /= SEASON_LENGTH;
            for (int d = 0; d < SEASON_LENGTH; d++) {
                seasons[d] -= meanOffset;
            }
            working = new double[n];
            for (int i = 0; i < n; i++) {
                working[i] = y[i] - seasons[i % SEASON_LENGTH];
            }
        }

        int head = Math.min(n, spec.hasSeason() ? SEASON_LENGTH * 2 : 10);
        if (!spec.hasTrend()) {
            double sum = 0.0;
            int w = Math.min(n, SEASON_LENGTH);
            for (int i = 0; i < w; i++) {
                sum += working[i];
            }
            return new InitState(sum / w, 0.0, seasons);
        }

        // Ordinary least squares over the initial window for (l0, b0).
        double sumX = 0.0;
        double sumY = 0.0;
        double sumXX = 0.0;
        double sumXY = 0.0;
        for (int i = 0; i < head; i++) {
            double x = i + 1.0;
            sumX += x;
            sumY += working[i];
            sumXX += x * x;
            sumXY += x * working[i];
        }
        double denom = head * sumXX - sumX * sumX;
        double slope = denom == 0.0 ? 0.0 : (head * sumXY - sumX * sumY) / denom;
        double intercept = (sumY - slope * sumX) / head;
        return new InitState(intercept, slope, seasons);
    }

    private static double evaluateSse(
            double[] y, EtsModelSpec spec, InitState init,
            double alpha, double beta, double gamma, double phi
    ) {
        return runFilter(y, spec, init, alpha, beta, gamma, phi).sse();
    }

    private static FinalState runFilter(
            double[] y, EtsModelSpec spec, InitState init,
            double alpha, double beta, double gamma, double phi
    ) {
        double l = init.l0();
        double b = spec.hasTrend() ? init.b0() : 0.0;
        double[] s = spec.hasSeason() ? Arrays.copyOf(init.s0(), SEASON_LENGTH) : null;
        double sse = 0.0;

        for (int t = 0; t < y.length; t++) {
            int seasonIdx = t % SEASON_LENGTH;
            double st = s != null ? s[seasonIdx] : 0.0;
            double trendTerm = spec.hasTrend() ? phi * b : 0.0;
            double yHat = l + trendTerm + st;
            double err = y[t] - yHat;
            sse += err * err;

            l = l + trendTerm + alpha * err;
            if (spec.hasTrend()) {
                b = trendTerm + beta * err;
            }
            if (s != null) {
                s[seasonIdx] = st + gamma * err;
            }
        }
        return new FinalState(l, b, s, sse);
    }

    private static EtsForecast forecastFromFit(FittedEts fit, int n, int horizon) {
        List<Double> mean = new ArrayList<>(horizon);
        List<Double> upper = new ArrayList<>(horizon);
        double phiSum = 0.0;
        double cjSquaredSum = 0.0;

        for (int h = 1; h <= horizon; h++) {
            if (fit.spec().hasTrend()) {
                phiSum += Math.pow(fit.phi(), h);
            }
            int seasonIdx = (n + h - 1) % SEASON_LENGTH;
            double seasonal = fit.seasons() != null ? fit.seasons()[seasonIdx] : 0.0;
            double point = fit.l() + (fit.spec().hasTrend() ? phiSum * fit.b() : 0.0) + seasonal;
            double variance = fit.sigma2() * (1.0 + cjSquaredSum);
            double hi = point + Z_80 * Math.sqrt(Math.max(0.0, variance));

            double p50Val = round4(Math.max(0.0, point));
            double p90Val = Math.max(p50Val, round4(Math.max(0.0, hi)));
            mean.add(p50Val);
            upper.add(p90Val);

            // Accumulate c_h^2 for step h+1.
            double ch = fit.alpha();
            if (fit.spec().hasTrend()) {
                ch += fit.beta() * phiSum;
            }
            if (fit.spec().hasSeason() && (h % SEASON_LENGTH == 0)) {
                ch += fit.gamma();
            }
            cjSquaredSum += ch * ch;
        }
        return new EtsForecast(mean, upper);
    }

    private static List<Double> baselineDaily(List<StatsForecastClient.Observation> history, int horizon) {
        List<Double> observed = new ArrayList<>();
        for (StatsForecastClient.Observation obs : history) {
            if (obs.y() != null) {
                observed.add(obs.y());
            }
        }
        int start = Math.max(0, observed.size() - 28);
        double sum = 0.0;
        int count = observed.size() - start;
        for (int i = start; i < observed.size(); i++) {
            sum += observed.get(i);
        }
        double daily = count > 0 ? sum / count : 0.0;
        double rounded = round4(Math.max(0.0, daily));
        List<Double> result = new ArrayList<>(horizon);
        for (int i = 0; i < horizon; i++) {
            result.add(rounded);
        }
        return result;
    }

    private static List<Double> upperQuantile(List<Double> p50) {
        List<Double> result = new ArrayList<>(p50.size());
        for (double value : p50) {
            result.add(round4(Math.max(0.0, value + POISSON_Z_80 * Math.sqrt(Math.max(value, 1.0)))));
        }
        return result;
    }

    private static Double wmape(List<Double> actual, List<Double> predicted) {
        double absErr = 0.0;
        double denom = 0.0;
        int pairs = 0;
        int limit = Math.min(actual.size(), predicted.size());
        for (int i = 0; i < limit; i++) {
            Double a = actual.get(i);
            if (a != null) {
                absErr += Math.abs(a - predicted.get(i));
                denom += a;
                pairs++;
            }
        }
        if (pairs == 0 || denom <= 0.0) {
            return null;
        }
        return Math.round((absErr / denom) * 1_000_000d) / 1_000_000d;
    }

    private static double meanSlice(List<Double> values, int from, int to) {
        double sum = 0.0;
        for (int i = from; i < to; i++) {
            sum += values.get(i);
        }
        return sum / Math.max(1, to - from);
    }

    private static List<Double> zeroes(int horizon) {
        List<Double> list = new ArrayList<>(horizon);
        for (int i = 0; i < horizon; i++) {
            list.add(0.0);
        }
        return list;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double round4(double value) {
        return Math.round(Math.max(0.0, value) * 10_000d) / 10_000d;
    }

    private static double envDouble(String name, double fallback) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int envInt(String name, int fallback) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return (int) Double.parseDouble(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String format2(double value) {
        return String.format(Locale.US, "%.2f", value);
    }

    private record SampleProfile(String confidence, int activeDays, int sellingDays) {
    }

    private record ColdStartResult(List<Double> p50, double ramp) {
    }

    private record GuardrailResult(List<Double> p50, List<Double> p90, boolean capped) {
    }

    record EtsForecast(List<Double> mean, List<Double> upper) {
    }

    private record EtsModelSpec(boolean hasTrend, boolean damped, boolean hasSeason) {
        int parameterCount(int seasonLength) {
            int count = 3; // alpha, l0, sigma2
            if (hasTrend) {
                count += 2; // beta, b0
            }
            if (damped) {
                count += 1; // phi
            }
            if (hasSeason) {
                count += seasonLength; // gamma + (seasonLength - 1) initial seasonal states
            }
            return count;
        }
    }

    private record InitState(double l0, double b0, double[] s0) {
    }

    private record FinalState(double l, double b, double[] seasons, double sse) {
    }

    private record FittedEts(
            EtsModelSpec spec,
            double alpha,
            double beta,
            double gamma,
            double phi,
            double l,
            double b,
            double[] seasons,
            double sigma2,
            double aicc
    ) {
    }
}
