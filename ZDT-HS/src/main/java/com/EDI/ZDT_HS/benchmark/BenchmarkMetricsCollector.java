package com.EDI.ZDT_HS.benchmark;

import com.EDI.ZDT_HS.hardware.HardwareMonitoringService;
import com.sun.management.OperatingSystemMXBean;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared high-resolution metrics collector used identically by Phase 1 (Before)
 * and Phase 2 (After) benchmark runs.
 */
public class BenchmarkMetricsCollector {

    private final HardwareMonitoringService hardwareService;
    private final MemoryMXBean memoryBean = ManagementFactory.getMemoryMXBean();
    private final OperatingSystemMXBean osBean =
            ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean s ? s : null;

    private final ConcurrentLinkedQueue<Long> latenciesNanos = new ConcurrentLinkedQueue<>();
    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong successfulRequests = new AtomicLong(0);
    private final AtomicLong failedRequests = new AtomicLong(0);
    private final AtomicLong interruptedRequests = new AtomicLong(0);
    private final AtomicLong validPredictions = new AtomicLong(0);

    private final List<Double> loadDurationsMs = Collections.synchronizedList(new ArrayList<>());
    private final List<Double> swapDurationsMs = Collections.synchronizedList(new ArrayList<>());
    private final List<Double> memorySamplesMb = Collections.synchronizedList(new ArrayList<>());
    private final List<Double> swapDuringMemorySamplesMb = Collections.synchronizedList(new ArrayList<>());
    private final List<Double> cpuUtilSamples = Collections.synchronizedList(new ArrayList<>());
    private final List<Double> cpuTempSamples = Collections.synchronizedList(new ArrayList<>());
    private final List<Double> pageFaultSamples = Collections.synchronizedList(new ArrayList<>());

    private final AtomicLong downtimeNanos = new AtomicLong(0);

    private double memoryBeforeMb = 0.0;
    private double memoryAfterMb = 0.0;
    private long startWallMs = 0L;
    private long endWallMs = 0L;
    private ScheduledExecutorService sampler;

    public BenchmarkMetricsCollector(HardwareMonitoringService hardwareService) {
        this.hardwareService = hardwareService;
    }

    public void startSampling() {
        System.gc();
        memoryBeforeMb = sampleProcessMemoryMb();
        startWallMs = System.currentTimeMillis();
        sampler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "benchmark-metrics-sampler");
            t.setDaemon(true);
            return t;
        });
        sampler.scheduleAtFixedRate(this::captureSystemSample, 0, 50, TimeUnit.MILLISECONDS);
    }

    public void stopSampling() {
        endWallMs = System.currentTimeMillis();
        if (sampler != null) {
            sampler.shutdownNow();
            try {
                sampler.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        captureSystemSample();
        memoryAfterMb = sampleProcessMemoryMb();
    }

    public void recordSuccess(long latencyNanos, boolean validPrediction) {
        totalRequests.incrementAndGet();
        successfulRequests.incrementAndGet();
        if (validPrediction) {
            validPredictions.incrementAndGet();
        }
        latenciesNanos.add(latencyNanos);
    }

    public void recordFailure(long latencyNanos, boolean interrupted) {
        totalRequests.incrementAndGet();
        failedRequests.incrementAndGet();
        if (interrupted) {
            interruptedRequests.incrementAndGet();
        }
        latenciesNanos.add(latencyNanos);
    }

    public void recordLoadDurationMs(double ms) {
        loadDurationsMs.add(ms);
    }

    public void recordSwapDurationMs(double ms) {
        swapDurationsMs.add(ms);
        swapDuringMemorySamplesMb.add(sampleProcessMemoryMb());
    }

    public void addDowntimeNanos(long nanos) {
        if (nanos > 0) {
            downtimeNanos.addAndGet(nanos);
        }
    }

    @SuppressWarnings("unchecked")
    private void captureSystemSample() {
        try {
            memorySamplesMb.add(sampleProcessMemoryMb());
            if (osBean != null) {
                double procCpu = osBean.getProcessCpuLoad();
                if (Double.isFinite(procCpu) && procCpu >= 0.0) {
                    cpuUtilSamples.add(Math.min(100.0, procCpu * 100.0));
                }
            }
            if (hardwareService != null) {
                Map<String, Object> hw = hardwareService.currentSnapshot(false);
                if (hw != null && hw.get("metrics") instanceof Map<?, ?> m) {
                    Object temp = m.get("cpuTempC");
                    if (temp instanceof Number n) {
                        cpuTempSamples.add(n.doubleValue());
                    }
                    Object pf = m.get("pageFaultRatePerSec");
                    if (pf instanceof Number n) {
                        pageFaultSamples.add(n.doubleValue());
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    public double sampleProcessMemoryMb() {
        long heapPlusNonHeap = memoryBean.getHeapMemoryUsage().getUsed()
                + memoryBean.getNonHeapMemoryUsage().getUsed();
        if (hardwareService != null) {
            try {
                Map<String, Object> hw = hardwareService.currentSnapshot(false);
                if (hw != null && hw.get("metrics") instanceof Map<?, ?> m) {
                    Object ws = m.get("processWorkingSetBytes");
                    if (ws instanceof Number n && n.longValue() > 0) {
                        return round2(n.longValue() / 1048576.0);
                    }
                }
            } catch (Exception ignored) {}
        }
        if (osBean != null) {
            long committed = osBean.getCommittedVirtualMemorySize();
            if (committed > 0) {
                return round2(Math.min(committed, heapPlusNonHeap) / 1048576.0);
            }
        }
        return round2(heapPlusNonHeap / 1048576.0);
    }

    public BenchmarkModels.PhaseRepetitionResult buildResult(
            String phase,
            int repetition,
            int swapsExecuted,
            Double avgGateEvalMs,
            Double avgPredictiveAdmissionMs,
            Double avgGovernanceOverheadMs,
            Double avgAuditOverheadMs,
            Double avgRetirementDurationMs,
            Long effectiveWatchdogDeadlineMs,
            Double clockRatio,
            Double fallbackTransitionMs,
            Double fp32RestorationMs,
            boolean auditChainValid) {

        long elapsedMs = Math.max(1L, endWallMs - startWallMs);
        List<Long> sorted = new ArrayList<>(latenciesNanos);
        Collections.sort(sorted);

        double avgLat = 0.0;
        if (!sorted.isEmpty()) {
            long sum = 0L;
            for (long v : sorted) sum += v;
            avgLat = round3((sum / (double) sorted.size()) / 1_000_000.0);
        }
        double p50 = percentileMs(sorted, 50);
        double p95 = percentileMs(sorted, 95);
        double p99 = percentileMs(sorted, 99);
        double maxLat = sorted.isEmpty() ? 0.0 : round3(sorted.get(sorted.size() - 1) / 1_000_000.0);

        double throughput = round2((successfulRequests.get() * 1000.0) / elapsedMs);
        double peakRamMb = memorySamplesMb.stream().mapToDouble(Double::doubleValue).max().orElse(memoryBeforeMb);
        peakRamMb = round2(Math.max(peakRamMb, Math.max(memoryBeforeMb, memoryAfterMb)));
        double duringMb = swapDuringMemorySamplesMb.isEmpty()
                ? peakRamMb
                : round2(mean(swapDuringMemorySamplesMb));
        double overheadMb = round2(Math.max(0.0, peakRamMb - memoryBeforeMb));

        return new BenchmarkModels.PhaseRepetitionResult(
                phase,
                repetition,
                elapsedMs,
                totalRequests.get(),
                successfulRequests.get(),
                failedRequests.get(),
                interruptedRequests.get(),
                validPredictions.get(),
                throughput,
                avgLat,
                p50,
                p95,
                p99,
                maxLat,
                swapsExecuted,
                round3(mean(loadDurationsMs)),
                round3(mean(swapDurationsMs)),
                round3(swapDurationsMs.stream().mapToDouble(Double::doubleValue).max().orElse(0.0)),
                round3(downtimeNanos.get() / 1_000_000.0),
                round2(memoryBeforeMb),
                duringMb,
                round2(memoryAfterMb),
                peakRamMb,
                overheadMb,
                cpuUtilSamples.isEmpty() ? null : round2(mean(cpuUtilSamples)),
                cpuTempSamples.isEmpty() ? null : round2(mean(cpuTempSamples)),
                pageFaultSamples.isEmpty() ? null : round2(mean(pageFaultSamples)),
                avgGateEvalMs,
                avgPredictiveAdmissionMs,
                avgGovernanceOverheadMs,
                avgAuditOverheadMs,
                avgRetirementDurationMs,
                effectiveWatchdogDeadlineMs,
                clockRatio,
                fallbackTransitionMs,
                fp32RestorationMs,
                validPredictions.get() == successfulRequests.get() && successfulRequests.get() > 0,
                auditChainValid
        );
    }

    private static double percentileMs(List<Long> sorted, int pct) {
        if (sorted.isEmpty()) return 0.0;
        int idx = (int) Math.ceil((pct / 100.0) * sorted.size()) - 1;
        idx = Math.max(0, Math.min(idx, sorted.size() - 1));
        return round3(sorted.get(idx) / 1_000_000.0);
    }

    private static double mean(List<Double> values) {
        if (values == null || values.isEmpty()) return 0.0;
        double sum = 0.0;
        int count = 0;
        synchronized (values) {
            for (Double d : values) {
                if (d != null && Double.isFinite(d)) {
                    sum += d;
                    count++;
                }
            }
        }
        return count > 0 ? sum / count : 0.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
