package com.EDI.ZDT_HS.benchmark;

import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.assessment.service.AssessmentEngine;
import com.EDI.ZDT_HS.assessment.service.AssessmentGate;
import com.EDI.ZDT_HS.assessment.service.AssessmentService;
import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.governance.AuditVerifier;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.governance.GovernanceGate;
import com.EDI.ZDT_HS.governance.GovernanceService;
import com.EDI.ZDT_HS.hardware.HardwareMonitoringService;
import com.EDI.ZDT_HS.hardware.HardwareSafetyGate;
import com.EDI.ZDT_HS.inference.InferenceService;
import com.EDI.ZDT_HS.inference.ModelRetiredException;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.liquidity.LiquidityFeatureEngine;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class BenchmarkService {

    private static final Logger log = LoggerFactory.getLogger(BenchmarkService.class);
    private static final long[] LIQUIDITY_SHAPE = {1L, LiquidityFeatureEngine.SEQUENCE_LENGTH, LiquidityFeatureEngine.NUM_FEATURES};
    private static final List<String> MODEL_SLOTS = List.of("liquidity-tcn", "liquidity-rnn", "liquidity-lstm", "liquidity-hybrid");
    private static final DateTimeFormatter RUN_ID_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final LiquidityFeatureEngine featureEngine;
    private final NaiveVersionManager versionManager;
    private final InferenceService inferenceService;
    private final GovernanceService governanceService;
    private final GovernanceGate governanceGate;
    private final AssessmentService assessmentService;
    private final AssessmentEngine assessmentEngine;
    private final AssessmentGate assessmentGate;
    private final HardwareMonitoringService hardwareService;
    private final HardwareSafetyGate hardwareSafetyGate;
    private final AuditWriter auditWriter;
    private final AuditVerifier auditVerifier;
    private final GovernedVersionRepository governedRepo;
    private final ZdtConfig zdtConfig;
    private final BenchmarkReportWriter reportWriter;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<Map<String, Object>> liveStatus = new AtomicReference<>(Map.of(
            "running", false,
            "phase", "IDLE",
            "repetition", 0,
            "totalRepetitions", 0,
            "step", "Ready"
    ));
    private volatile BenchmarkModels.BenchmarkReport latestReport;
    private final ExecutorService asyncRunner = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "benchmark-runner");
        t.setDaemon(true);
        return t;
    });

    public BenchmarkService(
            LiquidityFeatureEngine featureEngine,
            NaiveVersionManager versionManager,
            InferenceService inferenceService,
            GovernanceService governanceService,
            GovernanceGate governanceGate,
            AssessmentService assessmentService,
            AssessmentEngine assessmentEngine,
            AssessmentGate assessmentGate,
            HardwareMonitoringService hardwareService,
            HardwareSafetyGate hardwareSafetyGate,
            AuditWriter auditWriter,
            AuditVerifier auditVerifier,
            GovernedVersionRepository governedRepo,
            ZdtConfig zdtConfig,
            BenchmarkReportWriter reportWriter) {
        this.featureEngine = featureEngine;
        this.versionManager = versionManager;
        this.inferenceService = inferenceService;
        this.governanceService = governanceService;
        this.governanceGate = governanceGate;
        this.assessmentService = assessmentService;
        this.assessmentEngine = assessmentEngine;
        this.assessmentGate = assessmentGate;
        this.hardwareService = hardwareService;
        this.hardwareSafetyGate = hardwareSafetyGate;
        this.auditWriter = auditWriter;
        this.auditVerifier = auditVerifier;
        this.governedRepo = governedRepo;
        this.zdtConfig = zdtConfig;
        this.reportWriter = reportWriter;
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> s = new LinkedHashMap<>(liveStatus.get());
        if (latestReport != null) {
            s.put("latestRunId", latestReport.runId());
        }
        return s;
    }

    public BenchmarkModels.BenchmarkReport getLatestReport() {
        if (latestReport != null) {
            return latestReport;
        }
        List<Map<String, Object>> saved = reportWriter.listSavedRuns();
        if (!saved.isEmpty()) {
            String runId = String.valueOf(saved.get(0).get("runId"));
            latestReport = reportWriter.loadRun(runId);
            return latestReport;
        }
        return null;
    }

    public String startAsync(BenchmarkModels.BenchmarkRequest rawRequest) {
        BenchmarkModels.BenchmarkRequest req = (rawRequest != null ? rawRequest : new BenchmarkModels.BenchmarkRequest(null, null, null, null, null, null, null)).normalized();
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("A benchmark run is already in progress");
        }
        String runId = "bench-" + RUN_ID_FMT.format(Instant.now());
        updateStatus(true, "INITIALIZING", 0, req.repetitions(), "Preparing deterministic workload");
        asyncRunner.submit(() -> {
            try {
                executeInternal(runId, req);
            } catch (Exception e) {
                log.error("Async benchmark {} failed: {}", runId, e.getMessage(), e);
                updateStatus(false, "ERROR", 0, req.repetitions(), "Failed: " + e.getMessage());
            } finally {
                running.set(false);
            }
        });
        return runId;
    }

    public BenchmarkModels.BenchmarkReport runBlocking(BenchmarkModels.BenchmarkRequest rawRequest) throws Exception {
        BenchmarkModels.BenchmarkRequest req = (rawRequest != null ? rawRequest : new BenchmarkModels.BenchmarkRequest(null, null, null, null, null, null, null)).normalized();
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("A benchmark run is already in progress");
        }
        String runId = "bench-" + RUN_ID_FMT.format(Instant.now());
        try {
            return executeInternal(runId, req);
        } finally {
            running.set(false);
        }
    }

    private BenchmarkModels.BenchmarkReport executeInternal(String runId, BenchmarkModels.BenchmarkRequest req) throws Exception {
        String startedAt = Instant.now().toString();
        List<float[]> sequences = buildDeterministicSequences(32);

        List<BenchmarkModels.PhaseRepetitionResult> beforeReps = new ArrayList<>();
        List<BenchmarkModels.PhaseRepetitionResult> afterReps = new ArrayList<>();

        for (int rep = 1; rep <= req.repetitions(); rep++) {
            updateStatus(true, "PHASE_1_BEFORE", rep, req.repetitions(),
                    "Running conventional stop-the-world hot-swap repetition " + rep + "/" + req.repetitions());
            beforeReps.add(runBeforeRepetition(rep, req, sequences));
        }

        String originalActiveId = versionManager.getCurrentVersionId();
        String originalActivePath = resolveModelPath(originalActiveId);

        waitForThermalHeadroom(8000L);

        // Pause the background MNIST (v1-int8 <-> v2) auto-switcher daemon while the
        // [1,15,10] Liquidity benchmark runs, while keeping HardwareSafetyGate 100% active
        // and handling INT8 fallback explicitly via liquidity-tcn-int8.
        boolean prevSelfHealing = zdtConfig.getHardware() != null && zdtConfig.getHardware().isSelfHealingEnabled();
        if (zdtConfig.getHardware() != null) {
            zdtConfig.getHardware().setSelfHealingEnabled(false);
        }

        try {
            for (int rep = 1; rep <= req.repetitions(); rep++) {
                updateStatus(true, "PHASE_2_AFTER", rep, req.repetitions(),
                        "Running ZDT-HS pipeline repetition " + rep + "/" + req.repetitions());
                afterReps.add(runAfterRepetition(runId, rep, req, sequences));
            }
        } finally {
            restoreOriginalActiveModel(originalActiveId, originalActivePath);
            if (zdtConfig.getHardware() != null) {
                zdtConfig.getHardware().setSelfHealingEnabled(prevSelfHealing);
            }
        }

        String completedAt = Instant.now().toString();
        Map<String, Object> env = collectEnvironmentInfo();
        List<String> notes = buildHonestNotes(env);

        BenchmarkModels.BenchmarkReport report = reportWriter.buildAndPersist(
                runId, startedAt, completedAt, req, env, beforeReps, afterReps, notes);
        this.latestReport = report;
        updateStatus(false, "COMPLETED", req.repetitions(), req.repetitions(),
                "Completed run " + runId + " (" + req.repetitions() + " repetitions per phase)");
        return report;
    }

    private BenchmarkModels.PhaseRepetitionResult runBeforeRepetition(
            int rep,
            BenchmarkModels.BenchmarkRequest req,
            List<float[]> sequences) throws Exception {

        BenchmarkMetricsCollector collector = new BenchmarkMetricsCollector(hardwareService);
        try (ConventionalHotSwapEngine engine = new ConventionalHotSwapEngine()) {
            String initialPath = resolveModelPath(MODEL_SLOTS.get(0));
            double initLoadMs = engine.loadInitial(initialPath, sequences.get(0), LIQUIDITY_SHAPE);
            collector.recordLoadDurationMs(initLoadMs);

            // Identical warmup
            for (int w = 0; w < req.warmupRequests(); w++) {
                float[] logits = engine.inferWithTimeout(sequences.get(w % sequences.size()), LIQUIDITY_SHAPE, 5000L);
                if (!isValidLiquidityLogits(logits)) {
                    throw new IllegalStateException("Warmup returned invalid logits");
                }
            }

            collector.startSampling();
            AtomicBoolean stopWorkers = new AtomicBoolean(false);
            ExecutorService pool = Executors.newFixedThreadPool(req.concurrency());
            List<Future<?>> futures = new ArrayList<>();

            for (int w = 0; w < req.concurrency(); w++) {
                final int workerIdx = w;
                futures.add(pool.submit(() -> {
                    int idx = workerIdx;
                    while (!stopWorkers.get()) {
                        float[] seq = sequences.get(idx % sequences.size());
                        idx++;
                        long t0 = System.nanoTime();
                        try {
                            float[] logits = engine.inferWithTimeout(seq, LIQUIDITY_SHAPE, req.clientTimeoutMs());
                            long lat = System.nanoTime() - t0;
                            collector.recordSuccess(lat, isValidLiquidityLogits(logits));
                        } catch (ConventionalHotSwapEngine.SwapBlockedTimeoutException timeoutEx) {
                            collector.recordFailure(System.nanoTime() - t0, true);
                        } catch (Exception e) {
                            collector.recordFailure(System.nanoTime() - t0, false);
                        }
                        if (!stopWorkers.get()) {
                            try { Thread.sleep(6); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                        }
                    }
                }));
            }

            int swapsExecuted = 0;
            long intervalMs = Math.max(150L, req.durationMs() / (req.swapCount() + 1));
            long endTarget = System.currentTimeMillis() + req.durationMs();

            for (int s = 1; s <= req.swapCount(); s++) {
                long sleepFor = Math.min(intervalMs, Math.max(20L, endTarget - System.currentTimeMillis()));
                if (sleepFor > 0) Thread.sleep(sleepFor);
                String nextSlot = MODEL_SLOTS.get(s % MODEL_SLOTS.size());
                String nextPath = resolveModelPath(nextSlot);
                ConventionalHotSwapEngine.SwapTiming timing =
                        engine.swapBlocking(nextPath, sequences.get(0), LIQUIDITY_SHAPE);
                collector.recordLoadDurationMs(timing.loadMs());
                collector.recordSwapDurationMs(timing.swapMs());
                collector.addDowntimeNanos(timing.downtimeNanos());
                swapsExecuted++;
            }

            long remaining = endTarget - System.currentTimeMillis();
            if (remaining > 0) Thread.sleep(remaining);

            stopWorkers.set(true);
            for (Future<?> f : futures) {
                try { f.get(5, TimeUnit.SECONDS); } catch (Exception ignored) {}
            }
            pool.shutdownNow();
            collector.stopSampling();

            return collector.buildResult(
                    "BEFORE", rep, swapsExecuted,
                    null, null, null, null, null, null, null, null, null,
                    true
            );
        }
    }

    private BenchmarkModels.PhaseRepetitionResult runAfterRepetition(
            String runId,
            int rep,
            BenchmarkModels.BenchmarkRequest req,
            List<float[]> sequences) throws Exception {

        BenchmarkMetricsCollector collector = new BenchmarkMetricsCollector(hardwareService);
        List<String> registeredForCleanup = new ArrayList<>();
        List<Double> gateEvalMsList = new ArrayList<>();
        List<Double> predAdmissionMsList = new ArrayList<>();
        List<Double> govOverheadMsList = new ArrayList<>();
        List<Double> auditOverheadMsList = new ArrayList<>();
        List<Double> retirementMsList = new ArrayList<>();

        try {
            // 1. Onboard and activate initial ZDT-HS governed model slot for this repetition
            String firstSlot = MODEL_SLOTS.get(0);
            String firstId = benchId(runId, rep, 0, firstSlot);
            String firstPath = resolveModelPath(firstSlot);
            OnboardTiming initOnboard = onboardAndAssess(firstId, firstPath);
            registeredForCleanup.add(firstId);
            collector.recordLoadDurationMs(initOnboard.loadMs());
            govOverheadMsList.add(initOnboard.govAndAssessMs());
            try {
                versionManager.swapTo(firstId);
            } catch (com.EDI.ZDT_HS.governance.SwapDeniedException denied) {
                waitForThermalHeadroom(4000L);
                try {
                    versionManager.swapTo(firstId);
                } catch (com.EDI.ZDT_HS.governance.SwapDeniedException stillDenied) {
                    String int8Fallback = resolveInt8FallbackId();
                    versionManager.ensureLoaded(int8Fallback, resolveModelPath(int8Fallback));
                    versionManager.swapToSelfHealing(int8Fallback, "BENCHMARK_THERMAL_PROTECTION_INIT");
                }
            }

            // Identical warmup through ZDT-HS InferenceService
            for (int w = 0; w < req.warmupRequests(); w++) {
                float[] logits = inferenceService.infer(sequences.get(w % sequences.size()), LIQUIDITY_SHAPE);
                if (!isValidLiquidityLogits(logits)) {
                    throw new IllegalStateException("ZDT-HS warmup returned invalid logits");
                }
            }

            collector.startSampling();
            AtomicBoolean stopWorkers = new AtomicBoolean(false);
            ExecutorService pool = Executors.newFixedThreadPool(req.concurrency());
            List<Future<?>> futures = new ArrayList<>();

            for (int w = 0; w < req.concurrency(); w++) {
                final int workerIdx = w;
                futures.add(pool.submit(() -> {
                    int idx = workerIdx;
                    while (!stopWorkers.get()) {
                        float[] seq = sequences.get(idx % sequences.size());
                        idx++;
                        long t0 = System.nanoTime();
                        try {
                            float[] logits = inferenceService.infer(seq, LIQUIDITY_SHAPE);
                            long lat = System.nanoTime() - t0;
                            collector.recordSuccess(lat, isValidLiquidityLogits(logits));
                        } catch (ModelRetiredException mre) {
                            // Retry-safe cooperative abort: retry once immediately on new active pointer
                            try {
                                float[] retryLogits = inferenceService.infer(seq, LIQUIDITY_SHAPE);
                                collector.recordSuccess(System.nanoTime() - t0, isValidLiquidityLogits(retryLogits));
                            } catch (Exception retryErr) {
                                collector.recordFailure(System.nanoTime() - t0, true);
                            }
                        } catch (Exception e) {
                            collector.recordFailure(System.nanoTime() - t0, false);
                        }
                        if (!stopWorkers.get()) {
                            try { Thread.sleep(6); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                        }
                    }
                }));
            }

            int swapsExecuted = 0;
            long intervalMs = Math.max(150L, req.durationMs() / (req.swapCount() + 1));
            long endTarget = System.currentTimeMillis() + req.durationMs();
            String currentBenchId = firstId;

            for (int s = 1; s <= req.swapCount(); s++) {
                long sleepFor = Math.min(intervalMs, Math.max(20L, endTarget - System.currentTimeMillis()));
                if (sleepFor > 0) Thread.sleep(sleepFor);

                String nextSlot = MODEL_SLOTS.get(s % MODEL_SLOTS.size());
                String nextId = benchId(runId, rep, s, nextSlot);
                String nextPath = resolveModelPath(nextSlot);

                // Standby onboarding (loads, SHA-256 validates, two-person approves, assesses while current keeps serving)
                OnboardTiming ot = onboardAndAssess(nextId, nextPath);
                registeredForCleanup.add(nextId);
                collector.recordLoadDurationMs(ot.loadMs());
                govOverheadMsList.add(ot.govAndAssessMs());

                // Measure predictive admission & Three-Gate evaluation timing
                long p0 = System.nanoTime();
                hardwareService.evaluateSwapAdmission(nextId, false);
                predAdmissionMsList.add((System.nanoTime() - p0) / 1_000_000.0);

                long g0 = System.nanoTime();
                governanceGate.evaluate(nextId);
                assessmentGate.evaluate(nextId);
                hardwareSafetyGate.evaluate(nextId, false);
                gateEvalMsList.add((System.nanoTime() - g0) / 1_000_000.0);

                ModelVersion outgoing = findLoaded(currentBenchId);

                // Atomic cutover through real ZDT-HS pipeline (Three-Gate + pointer switch + audit + eviction)
                long swap0 = System.nanoTime();
                try {
                    versionManager.swapTo(nextId);
                    double swapMs = (System.nanoTime() - swap0) / 1_000_000.0;
                    collector.recordSwapDurationMs(swapMs);
                    swapsExecuted++;
                } catch (com.EDI.ZDT_HS.governance.SwapDeniedException denied) {
                    // Real Gate 3 hardware protection triggered under thermal pressure: protect system via INT8 without interrupting inference
                    String int8Fallback = resolveInt8FallbackId();
                    versionManager.ensureLoaded(int8Fallback, resolveModelPath(int8Fallback));
                    versionManager.swapToSelfHealing(int8Fallback, "BENCHMARK_GATE3_THERMAL_FALLBACK");
                    double swapMs = (System.nanoTime() - swap0) / 1_000_000.0;
                    collector.recordSwapDurationMs(swapMs);
                    swapsExecuted++;
                    nextId = int8Fallback;
                }

                // Measure audit verification check overhead
                long a0 = System.nanoTime();
                auditVerifier.verify();
                auditOverheadMsList.add((System.nanoTime() - a0) / 1_000_000.0);

                // Measure cooperative retirement duration of the outgoing version
                if (outgoing != null) {
                    long ret0 = System.nanoTime();
                    long retDeadline = System.currentTimeMillis() + 2000L;
                    while (System.currentTimeMillis() < retDeadline
                            && outgoing.getState() != ModelVersion.State.CLOSED
                            && outgoing.getState() != ModelVersion.State.QUARANTINED) {
                        Thread.sleep(2);
                    }
                    retirementMsList.add((System.nanoTime() - ret0) / 1_000_000.0);
                }
                currentBenchId = nextId;
            }

            long remaining = endTarget - System.currentTimeMillis();
            if (remaining > 0) Thread.sleep(remaining);

            stopWorkers.set(true);
            for (Future<?> f : futures) {
                try { f.get(5, TimeUnit.SECONDS); } catch (Exception ignored) {}
            }
            pool.shutdownNow();
            collector.stopSampling();

            // Safe INT8 fallback & FP32 restoration timing probe (outside main load loop)
            Double fallbackMs = null;
            Double restoreMs = null;
            if (Boolean.TRUE.equals(req.runInt8FallbackProbe())) {
                String int8Id = resolveInt8FallbackId();
                String int8Path = resolveModelPath(int8Id);
                if (int8Path != null) {
                    long fb0 = System.nanoTime();
                    versionManager.ensureLoaded(int8Id, int8Path);
                    versionManager.swapToSelfHealing(int8Id, "BENCHMARK_INT8_PROBE");
                    float[] fbLogits = inferenceService.infer(sequences.get(0), LIQUIDITY_SHAPE);
                    if (isValidLiquidityLogits(fbLogits)) {
                        fallbackMs = round3((System.nanoTime() - fb0) / 1_000_000.0);
                    }

                    waitForThermalHeadroom(4000L);
                    String restoreId = firstId + "-restore";
                    OnboardTiming rt = onboardAndAssess(restoreId, firstPath);
                    registeredForCleanup.add(restoreId);
                    long rs0 = System.nanoTime();
                    try {
                        versionManager.swapTo(restoreId);
                        float[] rsLogits = inferenceService.infer(sequences.get(0), LIQUIDITY_SHAPE);
                        if (isValidLiquidityLogits(rsLogits)) {
                            restoreMs = round3((System.nanoTime() - rs0) / 1_000_000.0);
                        }
                    } catch (com.EDI.ZDT_HS.governance.SwapDeniedException denied) {
                        // Hardware still >= 80°C: ZDT-HS keeps INT8 active safely
                        log.info("FP32 restore probe skipped by Gate 3 thermal ceiling: {}", denied.getMessage());
                    }
                    govOverheadMsList.add(rt.govAndAssessMs());
                }
            }

            boolean auditOk = auditVerifier.verify().ok();
            return collector.buildResult(
                    "AFTER", rep, swapsExecuted,
                    round3(mean(gateEvalMsList)),
                    round3(mean(predAdmissionMsList)),
                    round3(mean(govOverheadMsList)),
                    round3(mean(auditOverheadMsList)),
                    round3(mean(retirementMsList)),
                    versionManager.getEffectiveDrainDeadlineMs(),
                    versionManager.getCurrentClockRatio(),
                    fallbackMs,
                    restoreMs,
                    auditOk
            );
        } finally {
            // Keep audit_events intact; do not delete audit chain history
            for (String id : registeredForCleanup) {
                try {
                    if (!id.equals(versionManager.getCurrentVersionId()) && findLoaded(id) != null) {
                        versionManager.retireVersion(id);
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    private record OnboardTiming(double loadMs, double govAndAssessMs) {}

    private OnboardTiming onboardAndAssess(String versionId, String path) throws Exception {
        long tLoad0 = System.nanoTime();
        GovernedVersionEntity reg = governanceService.register(versionId, path, "bench-operator", "ZDT-HS benchmark");
        double loadMs = (System.nanoTime() - tLoad0) / 1_000_000.0;

        long tGov0 = System.nanoTime();
        if (reg.getStatus().name().equals("REGISTERED")) {
            governanceService.validate(versionId, "bench-operator");
            governanceService.approve(versionId, "bench-reviewer", "ZDT-HS benchmark dual approval");
        }
        var asm = assessmentService.start(versionId, ModelCategory.OTHER, "benchmark", "bench-operator");
        assessmentEngine.evaluate(asm.getId());
        double govMs = (System.nanoTime() - tGov0) / 1_000_000.0;
        return new OnboardTiming(loadMs, govMs);
    }

    private String resolveInt8FallbackId() {
        return zdtConfig.getHardware() != null && zdtConfig.getHardware().getLiquidityInt8VersionId() != null
                ? zdtConfig.getHardware().getLiquidityInt8VersionId()
                : "liquidity-tcn-int8";
    }

    private void waitForThermalHeadroom(long maxWaitMs) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (System.currentTimeMillis() < deadline) {
            hardwareService.currentSnapshot(true);
            var eval = hardwareService.evaluateSwapAdmission("thermal-check", false);
            Double temp = eval.cpuTempC();
            Double predicted = eval.predictedPostSwapPeakTempC();
            if (temp == null || (temp < HardwareMonitoringService.SELF_HEALING_TRIGGER_TEMP_C
                    && (predicted == null || predicted < HardwareMonitoringService.NORMAL_ADMISSION_MAX_TEMP_C))) {
                return;
            }
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }

    private void restoreOriginalActiveModel(String originalId, String originalPath) {
        if (originalId == null || originalId.isBlank()) return;
        try {
            waitForThermalHeadroom(4000L);
            if (originalPath != null) {
                versionManager.ensureLoaded(originalId, originalPath);
            }
            if (findLoaded(originalId) != null) {
                try {
                    versionManager.swapTo(originalId);
                } catch (com.EDI.ZDT_HS.governance.SwapDeniedException denied) {
                    if (originalId.contains("int8")) {
                        versionManager.swapToSelfHealing(originalId, "BENCHMARK_RESTORE_INT8");
                    } else {
                        String safeInt8 = zdtConfig.getHardware() != null && zdtConfig.getHardware().getInt8FallbackVersionId() != null
                                ? zdtConfig.getHardware().getInt8FallbackVersionId()
                                : "v1-int8";
                        String safePath = resolveModelPath(safeInt8);
                        if (safePath != null) {
                            versionManager.ensureLoaded(safeInt8, safePath);
                            versionManager.swapToSelfHealing(safeInt8, "BENCHMARK_RESTORE_THERMAL_SAFE");
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed restoring original active version {}: {}", originalId, e.getMessage());
        }
    }

    private List<float[]> buildDeterministicSequences(int count) {
        LiquidityFeatureEngine isolatedEngine = LiquidityFeatureEngine.createIsolatedInstance();
        List<float[]> list = new ArrayList<>(count);
        int n = Math.max(1, isolatedEngine.getSampleDataSize());
        for (int i = 0; i < count; i++) {
            isolatedEngine.ingestSample(i % n, true);
            list.add(isolatedEngine.prepareSequence());
        }
        return list;
    }

    private static boolean isValidLiquidityLogits(float[] logits) {
        if (logits == null || logits.length < 2) return false;
        double a = logits[0];
        double b = logits[1];
        if (!Double.isFinite(a) || !Double.isFinite(b)) return false;
        double max = Math.max(a, b);
        double ea = Math.exp(a - max);
        double eb = Math.exp(b - max);
        double prob = eb / (ea + eb);
        return Double.isFinite(prob) && prob >= 0.0 && prob <= 1.0;
    }

    private ModelVersion findLoaded(String versionId) {
        return versionManager.getLoadedVersions().stream()
                .filter(v -> v.getVersionId().equals(versionId))
                .findFirst().orElse(null);
    }

    private String resolveModelPath(String versionId) {
        if (versionId == null) return null;
        if (zdtConfig.getModels() != null && zdtConfig.getModels().containsKey(versionId)) {
            String p = zdtConfig.getModels().get(versionId).getPath();
            if (p != null && !p.isBlank()) return p;
        }
        GovernedVersionEntity gov = governedRepo.findById(versionId).orElse(null);
        if (gov != null && gov.getSourcePath() != null) {
            return gov.getSourcePath();
        }
        return "src/main/resources/models/" + versionId + ".onnx";
    }

    private static String benchId(String runId, int rep, int step, String slot) {
        String shortRun = runId.length() > 12 ? runId.substring(runId.length() - 8) : runId;
        String shortSlot = slot.replace("liquidity-", "");
        return "b-" + shortRun + "-r" + rep + "-" + step + "-" + shortSlot;
    }

    private Map<String, Object> collectEnvironmentInfo() {
        Map<String, Object> hw = hardwareService.currentSnapshot(false);
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("os", System.getProperty("os.name", "Unknown"));
        env.put("javaVersion", System.getProperty("java.version", "Unknown"));
        env.put("cpuCores", Runtime.getRuntime().availableProcessors());
        env.put("models", MODEL_SLOTS);
        env.put("int8FallbackModel", "liquidity-tcn-int8");
        if (hw != null && hw.get("sensorSources") instanceof Map<?, ?> src) {
            env.put("lhmProviderOnline", src.get("temperatureProviderOnline"));
            env.put("lhmProviderStatus", src.get("temperatureProviderStatus"));
            env.put("clockSource", src.get("clockSource"));
            env.put("ramSource", src.get("ramSource"));
            env.put("pageFaultSource", src.get("pageFaultSource"));
        }
        return env;
    }

    private List<String> buildHonestNotes(Map<String, Object> env) {
        List<String> notes = new ArrayList<>();
        notes.add("Both phases execute identical Liquidity Gap Detector [1, 15, 10] sequences across liquidity-tcn, liquidity-rnn, liquidity-lstm, and liquidity-hybrid ONNX models.");
        notes.add("Phase 1 uses an isolated stop-the-world ReadWriteLock engine (ConventionalHotSwapEngine) with synchronous OrtSession close/load and client SLA timeout.");
        notes.add("Phase 2 executes through the production ZDT-HS pipeline (GovernanceService, AssessmentService/Engine, Three-Gate check, NaiveVersionManager atomic pointer switch, InferenceService lease pinning, cooperative retirement, adaptive watchdog, and SHA-256 AuditWriter).");
        if (!Boolean.TRUE.equals(env.get("lhmProviderOnline"))) {
            notes.add("LibreHardwareMonitor thermal provider was offline on this host during the benchmark; CPU temperature is honestly reported as Unavailable rather than simulated.");
        }
        return notes;
    }

    private void updateStatus(boolean isRunning, String phase, int rep, int totalReps, String step) {
        liveStatus.set(Map.of(
                "running", isRunning,
                "phase", phase,
                "repetition", rep,
                "totalRepetitions", totalReps,
                "step", step,
                "updatedAt", Instant.now().toString()
        ));
    }

    private static double mean(List<Double> values) {
        if (values == null || values.isEmpty()) return 0.0;
        double sum = 0.0;
        for (Double d : values) if (d != null) sum += d;
        return sum / values.size();
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
