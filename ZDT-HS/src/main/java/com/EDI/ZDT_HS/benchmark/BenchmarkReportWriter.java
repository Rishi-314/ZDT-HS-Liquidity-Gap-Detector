package com.EDI.ZDT_HS.benchmark;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

@Component
public class BenchmarkReportWriter {

    private static final Logger log = LoggerFactory.getLogger(BenchmarkReportWriter.class);
    public static final Path RESULTS_DIR = Paths.get("benchmark-results");

    private final ObjectMapper mapper;

    public BenchmarkReportWriter(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public BenchmarkModels.BenchmarkReport buildAndPersist(
            String runId,
            String startedAt,
            String completedAt,
            BenchmarkModels.BenchmarkRequest config,
            Map<String, Object> environment,
            List<BenchmarkModels.PhaseRepetitionResult> beforeReps,
            List<BenchmarkModels.PhaseRepetitionResult> afterReps,
            List<String> notes) {

        Map<String, BenchmarkModels.MetricAggregate> beforeSummary = summarize(beforeReps);
        Map<String, BenchmarkModels.MetricAggregate> afterSummary = summarize(afterReps);
        List<BenchmarkModels.ComparisonRow> table = buildComparisonTable(beforeSummary, afterSummary);
        Map<String, Object> zdtBreakdown = buildZdtBreakdown(afterReps);

        BenchmarkModels.BenchmarkReport report = new BenchmarkModels.BenchmarkReport(
                runId,
                startedAt,
                completedAt,
                config,
                environment,
                beforeReps,
                afterReps,
                beforeSummary,
                afterSummary,
                table,
                zdtBreakdown,
                notes
        );

        persistReport(report);
        return report;
    }

    public List<Map<String, Object>> listSavedRuns() {
        List<Map<String, Object>> runs = new ArrayList<>();
        if (!Files.isDirectory(RESULTS_DIR)) {
            return runs;
        }
        try (var stream = Files.list(RESULTS_DIR)) {
            List<Path> dirs = stream.filter(Files::isDirectory)
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            for (Path dir : dirs) {
                Path jsonPath = dir.resolve("benchmark-report.json");
                if (Files.isRegularFile(jsonPath)) {
                    try {
                        BenchmarkModels.BenchmarkReport rep = mapper.readValue(
                                Files.readString(jsonPath, StandardCharsets.UTF_8),
                                BenchmarkModels.BenchmarkReport.class);
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("runId", rep.runId());
                        item.put("startedAt", rep.startedAt());
                        item.put("completedAt", rep.completedAt());
                        item.put("repetitions", rep.config().repetitions());
                        item.put("durationMs", rep.config().durationMs());
                        item.put("concurrency", rep.config().concurrency());
                        runs.add(item);
                    } catch (Exception e) {
                        log.debug("Skipping unreadable benchmark run {}: {}", dir, e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed listing benchmark runs: {}", e.getMessage());
        }
        return runs;
    }

    public BenchmarkModels.BenchmarkReport loadRun(String runId) {
        if (runId == null || runId.isBlank() || runId.contains("..") || runId.contains("/") || runId.contains("\\")) {
            throw new IllegalArgumentException("Invalid runId");
        }
        Path jsonPath = RESULTS_DIR.resolve(runId).resolve("benchmark-report.json");
        if (!Files.isRegularFile(jsonPath)) {
            throw new IllegalArgumentException("Benchmark run not found: " + runId);
        }
        try {
            return mapper.readValue(Files.readString(jsonPath, StandardCharsets.UTF_8),
                    BenchmarkModels.BenchmarkReport.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed reading benchmark run " + runId + ": " + e.getMessage(), e);
        }
    }

    public String renderComparisonCsv(BenchmarkModels.BenchmarkReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("metricKey,metricName,unit,direction,beforeMean,beforeStdDev,afterMean,afterStdDev,improvementPct,improvementText\n");
        for (BenchmarkModels.ComparisonRow r : report.comparisonTable()) {
            sb.append(csv(r.metricKey())).append(',')
              .append(csv(r.metricName())).append(',')
              .append(csv(r.unit())).append(',')
              .append(csv(r.direction())).append(',')
              .append(r.beforeMean() != null ? r.beforeMean() : "").append(',')
              .append(r.beforeStdDev() != null ? r.beforeStdDev() : "").append(',')
              .append(r.afterMean() != null ? r.afterMean() : "").append(',')
              .append(r.afterStdDev() != null ? r.afterStdDev() : "").append(',')
              .append(r.improvementPct() != null ? r.improvementPct() : "").append(',')
              .append(csv(r.improvementText())).append('\n');
        }
        return sb.toString();
    }

    private void persistReport(BenchmarkModels.BenchmarkReport report) {
        try {
            Path runDir = RESULTS_DIR.resolve(report.runId());
            Files.createDirectories(runDir);

            String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report);
            Files.writeString(runDir.resolve("benchmark-report.json"), json, StandardCharsets.UTF_8);
            Files.writeString(runDir.resolve("benchmark-comparison.csv"), renderComparisonCsv(report), StandardCharsets.UTF_8);
            Files.writeString(runDir.resolve("benchmark-raw-repetitions.csv"), renderRawRepetitionsCsv(report), StandardCharsets.UTF_8);
            Files.writeString(runDir.resolve("benchmark-report.md"), renderMarkdown(report), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("Failed persisting benchmark artifacts for {}: {}", report.runId(), e.getMessage());
        }
    }

    private String renderRawRepetitionsCsv(BenchmarkModels.BenchmarkReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("phase,repetition,durationMs,totalRequests,successfulRequests,failedRequests,interruptedRequests,throughputRps,avgLatencyMs,p50LatencyMs,p95LatencyMs,p99LatencyMs,maxLatencyMs,swapsExecuted,avgModelLoadMs,avgSwapDurationMs,inferenceDowntimeMs,memoryBeforeMb,memoryDuringMb,memoryAfterMb,peakRamMb,memoryOverheadMb,avgCpuUtilPct,avgCpuTempC,avgPageFaultRatePerSec,avgGateEvalMs,avgPredictiveAdmissionMs,avgGovernanceOverheadMs,avgAuditOverheadMs,avgRetirementDurationMs,fallbackTransitionMs,fp32RestorationMs,predictionIntegrityOk,auditChainValid\n");
        List<BenchmarkModels.PhaseRepetitionResult> all = new ArrayList<>();
        all.addAll(report.beforeRepetitions());
        all.addAll(report.afterRepetitions());
        for (var r : all) {
            sb.append(r.phase()).append(',')
              .append(r.repetition()).append(',')
              .append(r.durationMs()).append(',')
              .append(r.totalRequests()).append(',')
              .append(r.successfulRequests()).append(',')
              .append(r.failedRequests()).append(',')
              .append(r.interruptedRequests()).append(',')
              .append(r.throughputRps()).append(',')
              .append(r.avgLatencyMs()).append(',')
              .append(r.p50LatencyMs()).append(',')
              .append(r.p95LatencyMs()).append(',')
              .append(r.p99LatencyMs()).append(',')
              .append(r.maxLatencyMs()).append(',')
              .append(r.swapsExecuted()).append(',')
              .append(r.avgModelLoadMs()).append(',')
              .append(r.avgSwapDurationMs()).append(',')
              .append(r.inferenceDowntimeMs()).append(',')
              .append(r.memoryBeforeMb()).append(',')
              .append(r.memoryDuringMb()).append(',')
              .append(r.memoryAfterMb()).append(',')
              .append(r.peakRamMb()).append(',')
              .append(r.memoryOverheadMb()).append(',')
              .append(nullSafe(r.avgCpuUtilPct())).append(',')
              .append(nullSafe(r.avgCpuTempC())).append(',')
              .append(nullSafe(r.avgPageFaultRatePerSec())).append(',')
              .append(nullSafe(r.avgGateEvalMs())).append(',')
              .append(nullSafe(r.avgPredictiveAdmissionMs())).append(',')
              .append(nullSafe(r.avgGovernanceOverheadMs())).append(',')
              .append(nullSafe(r.avgAuditOverheadMs())).append(',')
              .append(nullSafe(r.avgRetirementDurationMs())).append(',')
              .append(nullSafe(r.fallbackTransitionMs())).append(',')
              .append(nullSafe(r.fp32RestorationMs())).append(',')
              .append(r.predictionIntegrityOk()).append(',')
              .append(r.auditChainValid()).append('\n');
        }
        return sb.toString();
    }

    private String renderMarkdown(BenchmarkModels.BenchmarkReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ZDT-HS Before vs After Benchmark Report (`").append(report.runId()).append("`)\n\n");
        sb.append("- **Started:** ").append(report.startedAt()).append("\n");
        sb.append("- **Completed:** ").append(report.completedAt()).append("\n");
        sb.append("- **Config:** repetitions=").append(report.config().repetitions())
          .append(", durationMs=").append(report.config().durationMs())
          .append(", concurrency=").append(report.config().concurrency())
          .append(", swapsPerRep=").append(report.config().swapCount())
          .append(", clientTimeoutMs=").append(report.config().clientTimeoutMs()).append("\n\n");
        sb.append("| Metric | Before ZDT-HS | After ZDT-HS | Improvement |\n");
        sb.append("|---|---|---|---|\n");
        for (var r : report.comparisonTable()) {
            String b = r.beforeMean() != null ? String.format(Locale.US, "%.3f %s (±%.3f)", r.beforeMean(), r.unit(), r.beforeStdDev() != null ? r.beforeStdDev() : 0.0) : "N/A";
            String a = r.afterMean() != null ? String.format(Locale.US, "%.3f %s (±%.3f)", r.afterMean(), r.unit(), r.afterStdDev() != null ? r.afterStdDev() : 0.0) : "N/A";
            sb.append("| ").append(r.metricName()).append(" | ").append(b).append(" | ").append(a).append(" | ").append(r.improvementText()).append(" |\n");
        }
        return sb.toString();
    }

    private Map<String, BenchmarkModels.MetricAggregate> summarize(List<BenchmarkModels.PhaseRepetitionResult> reps) {
        Map<String, BenchmarkModels.MetricAggregate> map = new LinkedHashMap<>();
        putAgg(map, "avgLatencyMs", reps, BenchmarkModels.PhaseRepetitionResult::avgLatencyMs);
        putAgg(map, "p50LatencyMs", reps, BenchmarkModels.PhaseRepetitionResult::p50LatencyMs);
        putAgg(map, "p95LatencyMs", reps, BenchmarkModels.PhaseRepetitionResult::p95LatencyMs);
        putAgg(map, "p99LatencyMs", reps, BenchmarkModels.PhaseRepetitionResult::p99LatencyMs);
        putAgg(map, "maxLatencyMs", reps, BenchmarkModels.PhaseRepetitionResult::maxLatencyMs);
        putAgg(map, "avgSwapDurationMs", reps, BenchmarkModels.PhaseRepetitionResult::avgSwapDurationMs);
        putAgg(map, "peakRamMb", reps, BenchmarkModels.PhaseRepetitionResult::peakRamMb);
        putAgg(map, "memoryOverheadMb", reps, BenchmarkModels.PhaseRepetitionResult::memoryOverheadMb);
        putAgg(map, "memoryBeforeMb", reps, BenchmarkModels.PhaseRepetitionResult::memoryBeforeMb);
        putAgg(map, "memoryDuringMb", reps, BenchmarkModels.PhaseRepetitionResult::memoryDuringMb);
        putAgg(map, "memoryAfterMb", reps, BenchmarkModels.PhaseRepetitionResult::memoryAfterMb);
        putAggNullable(map, "avgCpuUtilPct", reps, BenchmarkModels.PhaseRepetitionResult::avgCpuUtilPct);
        putAggNullable(map, "avgCpuTempC", reps, BenchmarkModels.PhaseRepetitionResult::avgCpuTempC);
        putAggNullable(map, "avgPageFaultRatePerSec", reps, BenchmarkModels.PhaseRepetitionResult::avgPageFaultRatePerSec);
        putAgg(map, "throughputRps", reps, BenchmarkModels.PhaseRepetitionResult::throughputRps);
        putAgg(map, "failedRequests", reps, r -> (double) r.failedRequests());
        putAgg(map, "inferenceDowntimeMs", reps, BenchmarkModels.PhaseRepetitionResult::inferenceDowntimeMs);
        putAgg(map, "avgModelLoadMs", reps, BenchmarkModels.PhaseRepetitionResult::avgModelLoadMs);
        return map;
    }

    private Map<String, Object> buildZdtBreakdown(List<BenchmarkModels.PhaseRepetitionResult> afterReps) {
        Map<String, BenchmarkModels.MetricAggregate> agg = new LinkedHashMap<>();
        putAggNullable(agg, "avgGateEvalMs", afterReps, BenchmarkModels.PhaseRepetitionResult::avgGateEvalMs);
        putAggNullable(agg, "avgPredictiveAdmissionMs", afterReps, BenchmarkModels.PhaseRepetitionResult::avgPredictiveAdmissionMs);
        putAggNullable(agg, "avgGovernanceOverheadMs", afterReps, BenchmarkModels.PhaseRepetitionResult::avgGovernanceOverheadMs);
        putAggNullable(agg, "avgAuditOverheadMs", afterReps, BenchmarkModels.PhaseRepetitionResult::avgAuditOverheadMs);
        putAggNullable(agg, "avgRetirementDurationMs", afterReps, BenchmarkModels.PhaseRepetitionResult::avgRetirementDurationMs);
        putAggNullable(agg, "effectiveWatchdogDeadlineMs", afterReps,
                r -> r.effectiveWatchdogDeadlineMs() != null ? r.effectiveWatchdogDeadlineMs().doubleValue() : null);
        putAggNullable(agg, "clockRatio", afterReps, BenchmarkModels.PhaseRepetitionResult::clockRatio);
        putAggNullable(agg, "fallbackTransitionMs", afterReps, BenchmarkModels.PhaseRepetitionResult::fallbackTransitionMs);
        putAggNullable(agg, "fp32RestorationMs", afterReps, BenchmarkModels.PhaseRepetitionResult::fp32RestorationMs);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metrics", agg);
        out.put("allAuditChainsValid", afterReps.stream().allMatch(BenchmarkModels.PhaseRepetitionResult::auditChainValid));
        out.put("allPredictionsValid", afterReps.stream().allMatch(BenchmarkModels.PhaseRepetitionResult::predictionIntegrityOk));
        return out;
    }

    private List<BenchmarkModels.ComparisonRow> buildComparisonTable(
            Map<String, BenchmarkModels.MetricAggregate> before,
            Map<String, BenchmarkModels.MetricAggregate> after) {
        List<BenchmarkModels.ComparisonRow> rows = new ArrayList<>();
        rows.add(row("avgLatencyMs", "Average inference latency", "ms", "LOWER_BETTER", before, after));
        rows.add(row("p50LatencyMs", "P50 latency", "ms", "LOWER_BETTER", before, after));
        rows.add(row("p95LatencyMs", "P95 latency", "ms", "LOWER_BETTER", before, after));
        rows.add(row("p99LatencyMs", "P99 latency", "ms", "LOWER_BETTER", before, after));
        rows.add(row("maxLatencyMs", "Max latency", "ms", "LOWER_BETTER", before, after));
        rows.add(row("avgSwapDurationMs", "Model swap duration", "ms", "LOWER_BETTER", before, after));
        rows.add(row("peakRamMb", "Peak RAM usage", "MB", "LOWER_BETTER", before, after));
        rows.add(row("memoryOverheadMb", "Memory overhead", "MB", "LOWER_BETTER", before, after));
        rows.add(row("avgCpuUtilPct", "CPU utilization", "%", "LOWER_BETTER", before, after));
        rows.add(row("avgCpuTempC", "CPU temperature", "°C", "LOWER_BETTER", before, after));
        rows.add(row("avgPageFaultRatePerSec", "Page-fault rate", "/s", "LOWER_BETTER", before, after));
        rows.add(row("throughputRps", "Throughput", "req/s", "HIGHER_BETTER", before, after));
        rows.add(row("failedRequests", "Failed requests", "count", "LOWER_BETTER", before, after));
        rows.add(row("inferenceDowntimeMs", "Inference downtime", "ms", "LOWER_BETTER", before, after));
        rows.add(row("avgModelLoadMs", "Model loading time", "ms", "LOWER_BETTER", before, after));
        return rows;
    }

    private BenchmarkModels.ComparisonRow row(
            String key, String name, String unit, String direction,
            Map<String, BenchmarkModels.MetricAggregate> before,
            Map<String, BenchmarkModels.MetricAggregate> after) {
        BenchmarkModels.MetricAggregate b = before.get(key);
        BenchmarkModels.MetricAggregate a = after.get(key);
        if (b == null || a == null) {
            return new BenchmarkModels.ComparisonRow(key, name, unit, direction,
                    b != null ? b.mean() : null, b != null ? b.stdDev() : null,
                    a != null ? a.mean() : null, a != null ? a.stdDev() : null,
                    null, "Unavailable (sensor offline)", false);
        }

        double bm = b.mean();
        double am = a.mean();
        Double pct = null;
        String text;

        if (bm == 0.0 && am == 0.0) {
            pct = 0.0;
            text = "0.0% (both 0)";
        } else if (bm == 0.0) {
            text = am > 0.0 ? String.format(Locale.US, "+%.2f %s (from 0)", am, unit) : "0.0%";
        } else {
            double rawPct = "HIGHER_BETTER".equals(direction)
                    ? ((am - bm) / Math.abs(bm)) * 100.0
                    : ((bm - am) / Math.abs(bm)) * 100.0;
            pct = round2(rawPct);
            if (Math.abs(pct) < 0.05) {
                text = "0.0% (parity)";
            } else if (pct > 0) {
                text = String.format(Locale.US, "+%.1f%% better", pct);
            } else {
                text = String.format(Locale.US, "%.1f%% (%s)", pct, "HIGHER_BETTER".equals(direction) ? "lower" : "higher overhead");
            }
        }
        return new BenchmarkModels.ComparisonRow(key, name, unit, direction, bm, b.stdDev(), am, a.stdDev(), pct, text, true);
    }

    private void putAgg(Map<String, BenchmarkModels.MetricAggregate> map, String key,
                        List<BenchmarkModels.PhaseRepetitionResult> reps,
                        Function<BenchmarkModels.PhaseRepetitionResult, Double> fn) {
        List<Double> vals = reps.stream().map(fn).toList();
        map.put(key, aggregate(vals));
    }

    private void putAggNullable(Map<String, BenchmarkModels.MetricAggregate> map, String key,
                                List<BenchmarkModels.PhaseRepetitionResult> reps,
                                Function<BenchmarkModels.PhaseRepetitionResult, Double> fn) {
        List<Double> vals = reps.stream().map(fn).filter(v -> v != null && Double.isFinite(v)).toList();
        if (!vals.isEmpty()) {
            map.put(key, aggregate(vals));
        }
    }

    private static BenchmarkModels.MetricAggregate aggregate(List<Double> vals) {
        double sum = 0.0;
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (double v : vals) {
            sum += v;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        double mean = sum / vals.size();
        double sq = 0.0;
        for (double v : vals) {
            double d = v - mean;
            sq += d * d;
        }
        double std = vals.size() > 1 ? Math.sqrt(sq / (vals.size() - 1)) : 0.0;
        return new BenchmarkModels.MetricAggregate(round3(mean), round3(std), round3(min), round3(max));
    }

    private static String csv(String v) {
        if (v == null) return "";
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static String nullSafe(Double v) {
        return v != null ? String.valueOf(v) : "";
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
