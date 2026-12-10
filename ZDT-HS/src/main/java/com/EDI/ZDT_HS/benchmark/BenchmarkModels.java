package com.EDI.ZDT_HS.benchmark;

import java.util.List;
import java.util.Map;

public final class BenchmarkModels {

    private BenchmarkModels() {}

    public record BenchmarkRequest(
            Integer repetitions,
            Long durationMs,
            Integer concurrency,
            Integer swapCount,
            Long clientTimeoutMs,
            Integer warmupRequests,
            Boolean runInt8FallbackProbe
    ) {
        public BenchmarkRequest normalized() {
            int reps = repetitions != null ? Math.max(1, Math.min(10, repetitions)) : 3;
            long dur = durationMs != null ? Math.max(1000L, Math.min(30000L, durationMs)) : 3000L;
            int conc = concurrency != null ? Math.max(1, Math.min(16, concurrency)) : 4;
            int swaps = swapCount != null ? Math.max(1, Math.min(12, swapCount)) : 4;
            long timeout = clientTimeoutMs != null ? Math.max(5L, Math.min(10000L, clientTimeoutMs)) : 20L;
            int warmup = warmupRequests != null ? Math.max(5, Math.min(500, warmupRequests)) : 30;
            boolean int8Probe = runInt8FallbackProbe == null || runInt8FallbackProbe;
            return new BenchmarkRequest(reps, dur, conc, swaps, timeout, warmup, int8Probe);
        }
    }

    public record PhaseRepetitionResult(
            String phase,
            int repetition,
            long durationMs,
            long totalRequests,
            long successfulRequests,
            long failedRequests,
            long interruptedRequests,
            long validPredictions,
            double throughputRps,
            double avgLatencyMs,
            double p50LatencyMs,
            double p95LatencyMs,
            double p99LatencyMs,
            double maxLatencyMs,
            int swapsExecuted,
            double avgModelLoadMs,
            double avgSwapDurationMs,
            double maxSwapDurationMs,
            double inferenceDowntimeMs,
            double memoryBeforeMb,
            double memoryDuringMb,
            double memoryAfterMb,
            double peakRamMb,
            double memoryOverheadMb,
            Double avgCpuUtilPct,
            Double avgCpuTempC,
            Double avgPageFaultRatePerSec,
            // ZDT-HS specific pipeline breakdown (0 / null for conventional baseline)
            Double avgGateEvalMs,
            Double avgPredictiveAdmissionMs,
            Double avgGovernanceOverheadMs,
            Double avgAuditOverheadMs,
            Double avgRetirementDurationMs,
            Long effectiveWatchdogDeadlineMs,
            Double clockRatio,
            Double fallbackTransitionMs,
            Double fp32RestorationMs,
            boolean predictionIntegrityOk,
            boolean auditChainValid
    ) {}

    public record MetricAggregate(
            double mean,
            double stdDev,
            double min,
            double max
    ) {}

    public record ComparisonRow(
            String metricKey,
            String metricName,
            String unit,
            String direction, // LOWER_BETTER, HIGHER_BETTER, INFO
            Double beforeMean,
            Double beforeStdDev,
            Double afterMean,
            Double afterStdDev,
            Double improvementPct,
            String improvementText,
            boolean available
    ) {}

    public record BenchmarkReport(
            String runId,
            String startedAt,
            String completedAt,
            BenchmarkRequest config,
            Map<String, Object> environment,
            List<PhaseRepetitionResult> beforeRepetitions,
            List<PhaseRepetitionResult> afterRepetitions,
            Map<String, MetricAggregate> beforeSummary,
            Map<String, MetricAggregate> afterSummary,
            List<ComparisonRow> comparisonTable,
            Map<String, Object> zdtOverheadBreakdown,
            List<String> notes
    ) {}
}
