package com.EDI.ZDT_HS.liquidity;

import com.EDI.ZDT_HS.assessment.domain.AssessmentEntity;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.assessment.repository.AssessmentRepository;
import com.EDI.ZDT_HS.assessment.service.AssessmentEngine;
import com.EDI.ZDT_HS.assessment.service.AssessmentService;
import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.governance.AuditVerifier;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.inference.InferenceService;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import com.EDI.ZDT_HS.service.ModelHistoryService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class LiquidityMonitorService {

    private static final Logger log = LoggerFactory.getLogger(LiquidityMonitorService.class);
    private static final long[] INPUT_SHAPE = {1L, LiquidityFeatureEngine.SEQUENCE_LENGTH, LiquidityFeatureEngine.NUM_FEATURES};

    public static final List<String> MODEL_TYPES = List.of("rnn", "lstm", "hybrid", "tcn");

    private record ModelMeta(String modelType, String versionId, String architecture, String bestFor) {}

    private static final Map<String, ModelMeta> MODEL_META = Map.of(
            "rnn", new ModelMeta("rnn", "liquidity-rnn", "Bidirectional GRU + Attention", "Chaotic / extreme spread-depth shocks"),
            "lstm", new ModelMeta("lstm", "liquidity-lstm", "Bidirectional LSTM + Attention", "Trending volatile regimes"),
            "hybrid", new ModelMeta("hybrid", "liquidity-hybrid", "Multi-scale CNN + CBAM + BiLSTM", "High-frequency noisy regimes"),
            "tcn", new ModelMeta("tcn", "liquidity-tcn", "Dilated Temporal ConvNet", "Normal / stable orderbook regimes")
    );

    private static final class ModelStats {
        long totalInferences = 0;
        long gapsDetected = 0;
        Double baselineProb = null;
        final Deque<Double> rollingProbs = new ArrayDeque<>();
        double lastProb = 0.0;
        String lastDecision = "—";
        double avgLatencyMs = 0.0;
        double lastLatencyMs = 0.0;
        long inferencesSinceDriftAlert = 0;
        String lastKnownState = null;
        String lastKnownInstance = null;

        synchronized void record(double prob, String decision, double latencyMs, int baselineWarmup) {
            totalInferences++;
            if ("GAP".equals(decision)) gapsDetected++;
            lastProb = prob;
            lastDecision = decision;
            lastLatencyMs = latencyMs;
            avgLatencyMs = totalInferences == 1 ? latencyMs : (avgLatencyMs * 0.8 + latencyMs * 0.2);

            rollingProbs.addLast(prob);
            if (rollingProbs.size() > 15) rollingProbs.removeFirst();

            if (totalInferences <= baselineWarmup) {
                baselineProb = rollingMean();
            }
            inferencesSinceDriftAlert++;
        }

        synchronized double rollingMean() {
            if (rollingProbs.isEmpty()) return 0.0;
            double sum = 0.0;
            for (double v : rollingProbs) sum += v;
            return sum / rollingProbs.size();
        }

        synchronized double driftDelta() {
            if (baselineProb == null || rollingProbs.isEmpty()) return 0.0;
            return rollingMean() - baselineProb;
        }

        synchronized void reset() {
            totalInferences = 0;
            gapsDetected = 0;
            baselineProb = null;
            rollingProbs.clear();
            lastProb = 0.0;
            lastDecision = "—";
            avgLatencyMs = 0.0;
            lastLatencyMs = 0.0;
            inferencesSinceDriftAlert = 0;
        }
    }

    private final LiquidityFeatureEngine featureEngine;
    private final SpectralRouter spectralRouter;
    private final InferenceService inferenceService;
    private final NaiveVersionManager versionManager;
    private final LiquidityDetectionRepository detectionRepo;
    private final ModelChangeEventRepository changeRepo;
    private final GovernedVersionRepository governedRepo;
    private final AssessmentRepository assessmentRepo;
    private final AssessmentService assessmentService;
    private final AssessmentEngine assessmentEngine;
    private final ModelHistoryService historyService;
    private final AuditWriter auditWriter;
    private final AuditVerifier auditVerifier;
    private final ZdtConfig zdtConfig;

    private final Map<String, ModelStats> statsByType = new ConcurrentHashMap<>();
    private final AtomicLong totalDetections = new AtomicLong(0);
    private final AtomicLong gapsDetected = new AtomicLong(0);
    private final AtomicInteger comparisonCount = new AtomicInteger(0);

    private volatile String routingMode = "AUTO"; // AUTO or PINNED
    private volatile String pinnedModel = "tcn";
    private volatile String activeModel = "tcn";
    private volatile String lastRegime = "NORMAL";
    private volatile double eventThreshold = 0.9976;
    private volatile boolean thermalFallbackActive = false;
    private volatile String thermalFallbackVersionId = "liquidity-tcn-int8";
    private volatile String thermalFallbackReason = null;
    private volatile SpectralRouter.SpectralMetrics lastSpectral = new SpectralRouter.SpectralMetrics(0, 0, 0, 0);
    private volatile Map<String, Object> latestDetection = null;
    private volatile Map<String, Object> lastComparison = null;

    private final CopyOnWriteArrayList<Runnable> stateListeners = new CopyOnWriteArrayList<>();
    private final ExecutorService notifyExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "liquidity-monitor-notifier");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean notifyPending = new AtomicBoolean(false);
    private volatile Map<String, Object> cachedAuditChain = Map.of("ok", true, "message", "chain OK", "lastSeq", 0L);
    private volatile long cachedAuditAt = 0L;
    private final AtomicBoolean auditRefreshRunning = new AtomicBoolean(false);

    public LiquidityMonitorService(
            LiquidityFeatureEngine featureEngine,
            SpectralRouter spectralRouter,
            InferenceService inferenceService,
            NaiveVersionManager versionManager,
            LiquidityDetectionRepository detectionRepo,
            ModelChangeEventRepository changeRepo,
            GovernedVersionRepository governedRepo,
            AssessmentRepository assessmentRepo,
            AssessmentService assessmentService,
            AssessmentEngine assessmentEngine,
            ModelHistoryService historyService,
            AuditWriter auditWriter,
            AuditVerifier auditVerifier,
            ZdtConfig zdtConfig) {
        this.featureEngine = featureEngine;
        this.spectralRouter = spectralRouter;
        this.inferenceService = inferenceService;
        this.versionManager = versionManager;
        this.detectionRepo = detectionRepo;
        this.changeRepo = changeRepo;
        this.governedRepo = governedRepo;
        this.assessmentRepo = assessmentRepo;
        this.assessmentService = assessmentService;
        this.assessmentEngine = assessmentEngine;
        this.historyService = historyService;
        this.auditWriter = auditWriter;
        this.auditVerifier = auditVerifier;
        this.zdtConfig = zdtConfig;

        for (String type : MODEL_TYPES) {
            statsByType.put(type, new ModelStats());
        }
    }

    @PreDestroy
    void shutdownNotifier() {
        stateListeners.clear();
        notifyExecutor.shutdownNow();
    }

    public void addStateListener(Runnable listener) {
        stateListeners.addIfAbsent(listener);
    }

    public void removeStateListener(Runnable listener) {
        stateListeners.remove(listener);
    }

    private void notifyStateChanged() {
        if (stateListeners.isEmpty()) return;
        if (notifyPending.compareAndSet(false, true)) {
            notifyExecutor.execute(() -> {
                notifyPending.set(false);
                for (Runnable r : stateListeners) {
                    try { r.run(); } catch (Exception ignored) {}
                }
            });
        }
    }

    private Map<String, Object> getAuditChainCached() {
        long now = System.currentTimeMillis();
        if (cachedAuditAt == 0L) {
            refreshAuditSync();
            return cachedAuditChain;
        }
        if (now - cachedAuditAt > 5000L && auditRefreshRunning.compareAndSet(false, true)) {
            notifyExecutor.execute(() -> {
                try { refreshAuditSync(); }
                finally { auditRefreshRunning.set(false); }
            });
        }
        return cachedAuditChain;
    }

    private void refreshAuditSync() {
        try {
            AuditVerifier.VerifyResult vr = auditVerifier.verify();
            cachedAuditChain = Map.of("ok", vr.ok(), "message", vr.message(), "lastSeq", vr.lastSeq());
        } catch (Exception e) {
            cachedAuditChain = Map.of("ok", false, "message", e.getMessage() != null ? e.getMessage() : "verify error", "lastSeq", 0);
        }
        cachedAuditAt = System.currentTimeMillis();
    }

    public static String normalizeModelType(String type) {
        if (type == null || type.isBlank()) return "tcn";
        String lower = type.trim().toLowerCase();
        if (lower.startsWith("liquidity-")) {
            lower = lower.substring("liquidity-".length());
        }
        if (!MODEL_META.containsKey(lower)) {
            throw new IllegalArgumentException("Unknown liquidity model type: " + type + ". Expected one of " + MODEL_TYPES);
        }
        return lower;
    }

    public Map<String, Object> detect(Integer sampleIndex, boolean sequential,
                                      Double bidPrice, Double askPrice, Double bidVol, Double askVol,
                                      String scenario) throws Exception {
        LiquidityFeatureEngine.ComputedFeatures features;
        if (scenario != null && !scenario.isBlank()) {
            features = featureEngine.ingestScenario(scenario);
        } else if (bidPrice != null && askPrice != null && bidVol != null) {
            features = featureEngine.ingestCustom(
                    bidPrice, askPrice, bidVol, askVol != null ? askVol : bidVol, null);
        } else {
            features = featureEngine.ingestSample(sampleIndex, sequential);
        }

        SpectralRouter.RoutingDecision routing = spectralRouter.route(
                featureEngine.recentPrices(100), features.spreadZ(), features.depthZ());
        lastSpectral = routing.spectral();

        String selectedModel = "PINNED".equals(routingMode)
                ? pinnedModel
                : (!sequential
                        ? MODEL_TYPES.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(MODEL_TYPES.size()))
                        : routing.selectedModel());
        String regime = routing.marketRegime();

        detectLifecycleChanges();
        checkRegimeAndRoutingChange(regime, selectedModel);

        activeModel = selectedModel;
        lastRegime = regime;

        float[] seqTensor = featureEngine.prepareSequence();
        String versionId = MODEL_META.get(selectedModel).versionId();
        if (thermalFallbackActive && thermalFallbackVersionId != null
                && findLoadedVersion(thermalFallbackVersionId) != null) {
            versionId = thermalFallbackVersionId;
        }

        long t0 = System.nanoTime();
        float[] logits = inferenceService.inferVersion(versionId, seqTensor, INPUT_SHAPE);
        double latencyMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 100.0) / 100.0;

        double aiProb = Math.round(softmaxClass1(logits) * 1_000_000.0) / 1_000_000.0;
        double threshold = eventThreshold;
        boolean aiGap = aiProb > threshold;
        boolean ruleGap = features.spreadZ() > 3.5 && features.depthZ() < -2.5;

        String decision;
        String confidence;
        if (aiGap && ruleGap) {
            decision = "GAP";
            confidence = "VERY_HIGH";
            gapsDetected.incrementAndGet();
        } else if (aiGap || ruleGap) {
            decision = "GAP";
            confidence = "HIGH";
            gapsDetected.incrementAndGet();
        } else {
            decision = "NO GAP";
            confidence = "HIGH";
        }
        totalDetections.incrementAndGet();

        ModelStats stats = statsByType.get(selectedModel);
        double prevAvgLat = stats.avgLatencyMs;
        long prevCount = stats.totalInferences;
        stats.record(aiProb, decision, latencyMs, 5);

        // Behavioral change detection
        checkBehavioralChanges(selectedModel, versionId, stats, aiProb, aiGap, ruleGap, decision, confidence, latencyMs, prevAvgLat, prevCount, features);

        // Persist detection record
        LiquidityDetectionEntity det = new LiquidityDetectionEntity();
        det.setDetectedAt(Instant.now());
        det.setTickTimestamp(features.timestamp());
        det.setSampleIndex(features.sampleIndex());
        det.setBestBid(features.bestBid());
        det.setBestAsk(features.bestAsk());
        det.setMidPrice(features.midPrice());
        det.setSpread(features.spread());
        det.setBidDepth(features.bidDepthTop5());
        det.setSpreadZ(features.spreadZ());
        det.setDepthZ(features.depthZ());
        det.setMarketRegime(regime);
        det.setModelUsed(selectedModel);
        det.setVersionId(versionId);
        det.setDecision(decision);
        det.setConfidence(confidence);
        det.setAiProbability(aiProb);
        det.setRuleTriggered(ruleGap);
        det.setLatencyMs(latencyMs);
        det.setCorrelationId(MDC.get("correlationId"));
        detectionRepo.save(det);

        Map<String, Object> response = buildDetectionResponse(features, selectedModel, versionId, regime, decision, confidence, aiProb, ruleGap, latencyMs);
        latestDetection = response;
        notifyStateChanged();
        return response;
    }

    public Map<String, Object> compareAll(Integer sampleIndex, boolean ingestNew) throws Exception {
        LiquidityFeatureEngine.ComputedFeatures features = ingestNew
                ? featureEngine.ingestSample(sampleIndex, false)
                : null;
        float[] seqTensor = featureEngine.prepareSequence();

        Map<String, Map<String, Object>> comparisons = new LinkedHashMap<>();
        double minProb = 1.0;
        double maxProb = 0.0;
        Set<String> decisions = new HashSet<>();

        for (String type : MODEL_TYPES) {
            String versionId = MODEL_META.get(type).versionId();
            Map<String, Object> entry = new LinkedHashMap<>();
            try {
                long t0 = System.nanoTime();
                float[] logits = inferenceService.inferVersion(versionId, seqTensor, INPUT_SHAPE);
                double latencyMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 100.0) / 100.0;
                double prob = Math.round(softmaxClass1(logits) * 1_000_000.0) / 1_000_000.0;
                boolean gap = prob > eventThreshold;
                String dec = gap ? "GAP" : "NO GAP";

                statsByType.get(type).record(prob, dec, latencyMs, 5);

                minProb = Math.min(minProb, prob);
                maxProb = Math.max(maxProb, prob);
                decisions.add(dec);

                entry.put("gap", gap);
                entry.put("probability", prob);
                entry.put("decision", dec);
                entry.put("confidence", gap ? "HIGH" : "LOW");
                entry.put("latencyMs", latencyMs);
                entry.put("versionId", versionId);
            } catch (Exception e) {
                entry.put("gap", false);
                entry.put("probability", 0.5);
                entry.put("decision", "ERROR");
                entry.put("confidence", "ERROR");
                entry.put("error", e.getMessage());
            }
            comparisons.put(type, entry);
        }

        comparisonCount.incrementAndGet();

        double spread = maxProb - minProb;
        if (decisions.size() > 1 || spread >= 0.35) {
            String summary = String.format(Locale.US,
                    "Cross-model divergence detected across 4 liquidity models (prob spread=%.3f, decisions=%s)",
                    spread, decisions);
            recordChange("MODEL_DISAGREEMENT", decisions.size() > 1 ? "WARN" : "INFO",
                    "ensemble",
                    String.format(Locale.US, "min=%.3f", minProb),
                    String.format(Locale.US, "max=%.3f", maxProb),
                    summary, false);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("timestamp", Instant.now().toString());
        out.put("probabilitySpread", Math.round(spread * 10000.0) / 10000.0);
        out.put("disagreement", decisions.size() > 1 || spread >= 0.35);
        if (features != null) {
            out.put("sampleIndex", features.sampleIndex());
            out.put("midPrice", features.midPrice());
        }
        out.put("comparisons", comparisons);
        lastComparison = out;
        notifyStateChanged();
        return out;
    }

    public Map<String, Object> updateConfig(String mode, String pinModel, Double threshold, String actor) {
        String who = (actor == null || actor.isBlank()) ? "operator" : actor.trim();
        List<String> changes = new ArrayList<>();

        if (mode != null && !mode.isBlank()) {
            String normalizedMode = mode.trim().toUpperCase();
            if (!normalizedMode.equals("AUTO") && !normalizedMode.equals("PINNED")) {
                throw new IllegalArgumentException("routingMode must be AUTO or PINNED");
            }
            if (!normalizedMode.equals(this.routingMode)) {
                String prev = this.routingMode;
                this.routingMode = normalizedMode;
                recordChange("CONFIG_CHANGE", "INFO", "router", prev, normalizedMode,
                        "Routing mode changed from " + prev + " to " + normalizedMode + " by " + who, true);
                changes.add("routingMode=" + normalizedMode);
            }
        }

        if (pinModel != null && !pinModel.isBlank()) {
            String norm = normalizeModelType(pinModel);
            if (!norm.equals(this.pinnedModel)) {
                String prev = this.pinnedModel;
                this.pinnedModel = norm;
                if ("PINNED".equals(this.routingMode)) {
                    this.activeModel = norm;
                }
                recordChange("CONFIG_CHANGE", "INFO", MODEL_META.get(norm).versionId(), prev, norm,
                        "Pinned model changed from " + prev + " to " + norm + " by " + who, true);
                changes.add("pinnedModel=" + norm);
            }
        }

        if (threshold != null) {
            if (threshold <= 0.0 || threshold >= 1.0) {
                throw new IllegalArgumentException("eventThreshold must be in (0, 1)");
            }
            if (Math.abs(threshold - this.eventThreshold) > 1e-9) {
                double prev = this.eventThreshold;
                this.eventThreshold = threshold;
                recordChange("CONFIG_CHANGE", "WARN", "threshold",
                        String.format(Locale.US, "%.4f", prev),
                        String.format(Locale.US, "%.4f", threshold),
                        String.format(Locale.US, "Gap detection threshold changed from %.4f to %.4f by %s", prev, threshold, who),
                        true);
                changes.add("eventThreshold=" + threshold);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("routingMode", routingMode);
        out.put("pinnedModel", pinnedModel);
        out.put("eventThreshold", eventThreshold);
        out.put("changesApplied", changes);
        notifyStateChanged();
        return out;
    }

    public Map<String, Object> hotSwapModel(String modelType, String customPath, String actor) throws Exception {
        String norm = normalizeModelType(modelType);
        String versionId = MODEL_META.get(norm).versionId();
        String who = (actor == null || actor.isBlank()) ? "operator" : actor.trim();

        String path = (customPath != null && !customPath.isBlank()) ? customPath.trim() : resolveConfiguredPath(versionId);
        ModelVersion before = findLoadedVersion(versionId);
        String oldInstance = before != null ? before.getInstanceId().substring(0, 8) : "none";

        versionManager.hotSwapSlot(versionId, path);

        ModelVersion after = findLoadedVersion(versionId);
        String newInstance = after != null ? after.getInstanceId().substring(0, 8) : "unknown";

        String summary = String.format(
                "Zero-downtime hot-swap completed on %s (%s -> %s); previous session draining safely",
                versionId, oldInstance, newInstance);
        recordChange("HOT_SWAP", "INFO", versionId, oldInstance, newInstance, summary, true);

        ModelStats stats = statsByType.get(norm);
        stats.lastKnownInstance = newInstance;
        stats.lastKnownState = after != null ? after.getState().name() : "ACTIVE";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("modelType", norm);
        out.put("versionId", versionId);
        out.put("previousInstance", oldInstance);
        out.put("newInstance", newInstance);
        out.put("actor", who);
        out.put("summary", summary);
        notifyStateChanged();
        return out;
    }

    public Map<String, Object> runModelAssessment(String modelType, String actor) {
        String norm = normalizeModelType(modelType);
        String versionId = MODEL_META.get(norm).versionId();
        String who = (actor == null || actor.isBlank()) ? "zdths-monitor" : actor.trim();

        Optional<AssessmentEntity> prevOpt = assessmentRepo.findTopByVersionIdOrderByStartedAtDesc(versionId);
        String prevStatus = prevOpt.map(a -> a.getOverallStatus() != null ? a.getOverallStatus().name() : "NONE").orElse("NONE");

        AssessmentEntity started = assessmentService.start(versionId, ModelCategory.DEEP_LEARNING, "liquidity-gap-detection", who);
        AssessmentEntity evaluated = assessmentEngine.evaluate(started.getId());

        String curStatus = evaluated.getOverallStatus() != null ? evaluated.getOverallStatus().name() : "UNKNOWN";
        String risk = evaluated.getRiskClass() != null ? evaluated.getRiskClass().name() : "UNKNOWN";
        String severity = "FAIL".equals(curStatus) ? "CRITICAL" : ("WARNING".equals(curStatus) ? "WARN" : "INFO");

        String summary = String.format(Locale.US,
                "ZDT-HS assessment for %s: status=%s, score=%.1f%%, completeness=%.1f%%, risk=%s",
                versionId, curStatus,
                evaluated.getComplianceScore() != null ? evaluated.getComplianceScore() : 0.0,
                evaluated.getCompletenessPct() != null ? evaluated.getCompletenessPct() : 0.0,
                risk);
        recordChange("ASSESSMENT_CHECK", severity, versionId, prevStatus, curStatus, summary, true);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assessmentId", evaluated.getId());
        out.put("versionId", versionId);
        out.put("overallStatus", curStatus);
        out.put("riskClass", risk);
        out.put("complianceScore", evaluated.getComplianceScore());
        out.put("completenessPct", evaluated.getCompletenessPct());
        notifyStateChanged();
        return out;
    }

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "running");
        out.put("sample_data_size", featureEngine.getSampleDataSize());
        out.put("buffer_size", featureEngine.getBufferSize());
        out.put("total_detections", totalDetections.get());
        out.put("gaps_detected", gapsDetected.get());
        out.put("routing_mode", routingMode);
        out.put("active_model", activeModel);
        out.put("market_regime", lastRegime);
        out.put("event_threshold", eventThreshold);
        List<String> loaded = MODEL_TYPES.stream()
                .filter(t -> findLoadedVersion(MODEL_META.get(t).versionId()) != null)
                .toList();
        out.put("models_loaded", loaded);
        return out;
    }

    public Map<String, Object> history(int limit) {
        List<LiquidityDetectionEntity> rows = detectionRepo.findTop50ByOrderByDetectedAtDesc();
        if (limit > 0 && rows.size() > limit) {
            rows = rows.subList(0, limit);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("history", rows);
        out.put("total", detectionRepo.count());
        return out;
    }

    public List<ModelChangeEventEntity> listChanges(String category) {
        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category)) {
            return changeRepo.findTop100ByCategoryOrderByDetectedAtDesc(category.trim().toUpperCase());
        }
        return changeRepo.findTop100ByOrderByDetectedAtDesc();
    }

    public ModelChangeEventEntity acknowledgeAlert(Long id) {
        ModelChangeEventEntity entity = changeRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Alert not found: " + id));
        entity.setAcknowledged(true);
        ModelChangeEventEntity saved = changeRepo.save(entity);
        notifyStateChanged();
        return saved;
    }

    public int acknowledgeAll() {
        List<ModelChangeEventEntity> unacked = changeRepo.findByAcknowledgedFalse();
        for (ModelChangeEventEntity e : unacked) {
            e.setAcknowledged(true);
        }
        changeRepo.saveAll(unacked);
        notifyStateChanged();
        return unacked.size();
    }

    public void clearBufferAndCounters() {
        featureEngine.clear();
        totalDetections.set(0);
        gapsDetected.set(0);
        latestDetection = null;
        lastComparison = null;
        statsByType.values().forEach(ModelStats::reset);
        recordChange("CONFIG_CHANGE", "INFO", "buffer", "active", "reset",
                "Detection buffer and rolling baselines cleared by operator", true);
        notifyStateChanged();
    }

    public Map<String, Object> monitorSnapshot() {
        detectLifecycleChanges();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("timestamp", Instant.now().toString());
        out.put("routingMode", routingMode);
        out.put("pinnedModel", pinnedModel);
        out.put("activeModel", activeModel);
        out.put("activeVersionId", thermalFallbackActive ? thermalFallbackVersionId : MODEL_META.get(activeModel).versionId());
        out.put("thermalFallbackActive", thermalFallbackActive);
        out.put("thermalFallbackVersionId", thermalFallbackVersionId);
        out.put("thermalFallbackReason", thermalFallbackReason);
        out.put("marketRegime", lastRegime);
        out.put("eventThreshold", eventThreshold);
        out.put("bufferSize", featureEngine.getBufferSize());
        out.put("sampleDataSize", featureEngine.getSampleDataSize());
        out.put("totalDetections", totalDetections.get());
        out.put("gapsDetected", gapsDetected.get());
        out.put("persistedDetections", detectionRepo.count());
        out.put("unacknowledgedAlerts", changeRepo.countByAcknowledgedFalse());
        out.put("comparisonCount", comparisonCount.get());
        out.put("spectral", lastSpectral);
        out.put("latestDetection", latestDetection);
        out.put("lastComparison", lastComparison);

        List<Map<String, Object>> modelCards = new ArrayList<>();
        for (String type : MODEL_TYPES) {
            ModelMeta meta = MODEL_META.get(type);
            ModelVersion mv = findLoadedVersion(meta.versionId());
            ModelStats stats = statsByType.get(type);
            GovernedVersionEntity gov = governedRepo.findById(meta.versionId()).orElse(null);
            AssessmentEntity assess = assessmentRepo.findTopByVersionIdOrderByStartedAtDesc(meta.versionId()).orElse(null);

            Map<String, Object> card = new LinkedHashMap<>();
            card.put("modelType", type);
            card.put("versionId", meta.versionId());
            card.put("architecture", meta.architecture());
            card.put("bestFor", meta.bestFor());
            card.put("isSelected", type.equals(activeModel));

            card.put("lifecycleState", mv != null ? mv.getState().name() : "UNLOADED");
            card.put("instanceId", mv != null ? mv.getInstanceId().substring(0, 8) : "—");
            card.put("activeRequests", mv != null ? mv.getActiveRequestCount() : 0);
            card.put("governanceStatus", gov != null ? gov.getStatus().name() : "UNREGISTERED");
            card.put("sha256Short", gov != null && gov.getSha256() != null ? gov.getSha256().substring(0, 12) : "—");

            synchronized (stats) {
                card.put("totalInferences", stats.totalInferences);
                card.put("gapsDetected", stats.gapsDetected);
                card.put("lastProbability", Math.round(stats.lastProb * 10000.0) / 10000.0);
                card.put("baselineProbability", stats.baselineProb != null ? Math.round(stats.baselineProb * 10000.0) / 10000.0 : null);
                card.put("rollingProbability", Math.round(stats.rollingMean() * 10000.0) / 10000.0);
                card.put("driftDelta", Math.round(stats.driftDelta() * 10000.0) / 10000.0);
                card.put("avgLatencyMs", Math.round(stats.avgLatencyMs * 100.0) / 100.0);
                card.put("lastLatencyMs", stats.lastLatencyMs);
                card.put("lastDecision", stats.lastDecision);
            }

            if (assess != null) {
                Map<String, Object> aMap = new LinkedHashMap<>();
                aMap.put("assessmentId", assess.getId());
                aMap.put("overallStatus", assess.getOverallStatus() != null ? assess.getOverallStatus().name() : null);
                aMap.put("riskClass", assess.getRiskClass() != null ? assess.getRiskClass().name() : null);
                aMap.put("complianceScore", assess.getComplianceScore());
                aMap.put("completenessPct", assess.getCompletenessPct());
                card.put("assessment", aMap);
            } else {
                card.put("assessment", null);
            }
            modelCards.add(card);
        }
        out.put("models", modelCards);

        out.put("recentDetections", detectionRepo.findTop50ByOrderByDetectedAtDesc().stream().limit(25).toList());
        out.put("recentChanges", changeRepo.findTop100ByOrderByDetectedAtDesc().stream().limit(40).toList());
        out.put("recentSwaps", historyService.recentSwaps().stream().limit(10).map(s -> Map.of(
                "from", s.getFromVersion() != null ? s.getFromVersion() : "—",
                "to", s.getToVersion(),
                "at", s.getSwappedAt().toString(),
                "correlationId", s.getCorrelationId() != null ? s.getCorrelationId() : ""
        )).toList());

        Map<String, Double> counters = new LinkedHashMap<>();
        counters.put("load", counterValue("model.load.count"));
        counters.put("swap", counterValue("model.swap.count"));
        counters.put("evict", counterValue("model.evict.count"));
        counters.put("quarantined", counterValue("model.quarantined.count"));
        out.put("zdtCounters", counters);

        out.put("auditChain", getAuditChainCached());

        return out;
    }

    private void checkRegimeAndRoutingChange(String newRegime, String newModel) {
        if (!newRegime.equals(lastRegime)) {
            String sev = ("CHAOTIC".equals(newRegime) || "TRENDING_VOLATILE".equals(newRegime)) ? "WARN" : "INFO";
            recordChange("REGIME_SHIFT", sev, MODEL_META.get(newModel).versionId(),
                    lastRegime + " (" + activeModel + ")",
                    newRegime + " (" + newModel + ")",
                    String.format("Market regime shifted %s -> %s; router selected %s", lastRegime, newRegime, newModel.toUpperCase()),
                    false);
        } else if (!newModel.equals(activeModel)) {
            recordChange("ROUTING_SWITCH", "INFO", MODEL_META.get(newModel).versionId(),
                    activeModel, newModel,
                    String.format("Intelligent router switched active model %s -> %s (regime=%s)", activeModel.toUpperCase(), newModel.toUpperCase(), newRegime),
                    false);
        }
    }

    private void checkBehavioralChanges(String modelType, String versionId, ModelStats stats,
                                        double aiProb, boolean aiGap, boolean ruleGap,
                                        String decision, String confidence, double latencyMs,
                                        double prevAvgLat, long prevCount,
                                        LiquidityFeatureEngine.ComputedFeatures features) {
        if ("GAP".equals(decision)) {
            String sev = "VERY_HIGH".equals(confidence) ? "CRITICAL" : "WARN";
            String summary = String.format(Locale.US,
                    "Liquidity gap detected by %s (%s): prob=%.4f, spreadZ=%.2f, depthZ=%.2f, spread=%.3f",
                    modelType.toUpperCase(), confidence, aiProb, features.spreadZ(), features.depthZ(), features.spread());
            recordChange("LIQUIDITY_GAP", sev, versionId, "NO GAP", "GAP (" + confidence + ")", summary, true);
        }

        if (aiGap != ruleGap) {
            String summary = aiGap
                    ? String.format(Locale.US, "AI/Rule divergence on %s: AI triggered (p=%.4f) while rules stayed normal", modelType.toUpperCase(), aiProb)
                    : String.format(Locale.US, "Rule/AI divergence on %s: Rules triggered (spreadZ=%.2f, depthZ=%.2f) while AI p=%.4f", modelType.toUpperCase(), features.spreadZ(), features.depthZ(), aiProb);
            recordChange("RULE_AI_DIVERGENCE", "WARN", versionId,
                    ruleGap ? "RULE=GAP" : "RULE=OK",
                    aiGap ? "AI=GAP" : "AI=OK",
                    summary, false);
        }

        double delta = stats.driftDelta();
        if (stats.totalInferences >= 8 && Math.abs(delta) >= 0.15 && stats.inferencesSinceDriftAlert >= 5) {
            stats.inferencesSinceDriftAlert = 0;
            String summary = String.format(Locale.US,
                    "Probability drift on %s: rolling mean %.4f vs baseline %.4f (delta=%+.4f)",
                    versionId, stats.rollingMean(), stats.baselineProb, delta);
            recordChange("PROBABILITY_DRIFT", "WARN", versionId,
                    String.format(Locale.US, "%.4f", stats.baselineProb),
                    String.format(Locale.US, "%.4f", stats.rollingMean()),
                    summary, true);
        }

        if (prevCount >= 5 && prevAvgLat > 0 && latencyMs > Math.max(25.0, prevAvgLat * 3.0)) {
            String summary = String.format(Locale.US,
                    "Inference latency spike on %s: %.2f ms (baseline avg %.2f ms)",
                    versionId, latencyMs, prevAvgLat);
            recordChange("LATENCY_SPIKE", "WARN", versionId,
                    String.format(Locale.US, "%.2f ms", prevAvgLat),
                    String.format(Locale.US, "%.2f ms", latencyMs),
                    summary, false);
        }
    }

    private void detectLifecycleChanges() {
        for (String type : MODEL_TYPES) {
            String versionId = MODEL_META.get(type).versionId();
            ModelStats stats = statsByType.get(type);
            ModelVersion mv = findLoadedVersion(versionId);
            String curState = mv != null ? mv.getState().name() : "UNLOADED";
            String curInst = mv != null ? mv.getInstanceId().substring(0, 8) : "none";

            synchronized (stats) {
                if (stats.lastKnownState != null && !stats.lastKnownState.equals(curState)) {
                    String sev = ("QUARANTINED".equals(curState) || "UNLOADED".equals(curState)) ? "CRITICAL" : "INFO";
                    recordChange("LIFECYCLE_CHANGE", sev, versionId, stats.lastKnownState, curState,
                            "ZDT-HS lifecycle state changed for " + versionId + ": " + stats.lastKnownState + " -> " + curState,
                            true);
                } else if (stats.lastKnownInstance != null && !stats.lastKnownInstance.equals(curInst) && !"none".equals(curInst)) {
                    recordChange("LIFECYCLE_CHANGE", "INFO", versionId, stats.lastKnownInstance, curInst,
                            "New ModelVersion instance loaded for " + versionId + ": " + stats.lastKnownInstance + " -> " + curInst,
                            false);
                }
                stats.lastKnownState = curState;
                stats.lastKnownInstance = curInst;
            }
        }
    }

    private void recordChange(String category, String severity, String modelId,
                              String prev, String curr, String summary, boolean writeAudit) {
        ModelChangeEventEntity ev = new ModelChangeEventEntity();
        ev.setDetectedAt(Instant.now());
        ev.setCategory(category);
        ev.setSeverity(severity);
        ev.setModelId(modelId);
        ev.setPreviousValue(prev);
        ev.setCurrentValue(curr);
        ev.setSummary(summary);
        ev.setAcknowledged(false);
        ev.setCorrelationId(MDC.get("correlationId"));
        changeRepo.save(ev);

        if (writeAudit) {
            try {
                auditWriter.append("LIQUIDITY_" + category, modelId != null ? modelId : "liquidity", "zdths-monitor",
                        Map.of(
                                "severity", severity,
                                "previous", prev != null ? prev : "",
                                "current", curr != null ? curr : "",
                                "summary", summary
                        ));
                cachedAuditAt = 0L;
            } catch (Exception e) {
                log.warn("Failed writing audit event for {}: {}", category, e.getMessage());
            }
        }
    }

    private Map<String, Object> buildDetectionResponse(
            LiquidityFeatureEngine.ComputedFeatures features,
            String selectedModel, String versionId, String regime,
            String decision, String confidence, double aiProb, boolean ruleGap, double latencyMs) {

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("success", true);
        resp.put("timestamp", features.timestamp());
        resp.put("decision", decision);
        resp.put("confidence", confidence);
        resp.put("model_used", selectedModel);
        resp.put("version_id", versionId);
        resp.put("int8_fallback", thermalFallbackActive && versionId.equals(thermalFallbackVersionId));
        resp.put("market_regime", regime);
        resp.put("ai_probability", aiProb);
        resp.put("latency_ms", latencyMs);
        resp.put("sample_index", features.sampleIndex());
        resp.put("rule_based", Map.of(
                "spread_z", features.spreadZ(),
                "depth_z", features.depthZ(),
                "spread_spike", features.spreadZ() > 3.5,
                "depth_collapse", features.depthZ() < -2.5,
                "triggered", ruleGap
        ));
        resp.put("orderbook", Map.of(
                "bid", features.bestBid(),
                "ask", features.bestAsk(),
                "mid", features.midPrice(),
                "spread", features.spread(),
                "depth", features.bidDepthTop5()
        ));
        return resp;
    }

    public void setThermalFallback(boolean active, String fallbackVersionId, String reason) {
        boolean prev = this.thermalFallbackActive;
        if (fallbackVersionId != null && !fallbackVersionId.isBlank()) {
            this.thermalFallbackVersionId = fallbackVersionId;
        }
        this.thermalFallbackActive = active;
        this.thermalFallbackReason = reason;
        if (prev != active) {
            if (active) {
                recordChange("SELF_HEALING_FALLBACK", "WARN", this.thermalFallbackVersionId,
                        "FP32", "INT8 (" + this.thermalFallbackVersionId + ")",
                        "Liquidity inference routed to lightweight INT8 fallback: " + (reason != null ? reason : "Thermal/RAM threshold"),
                        true);
            } else {
                recordChange("SELF_HEALING_RESTORE", "INFO", MODEL_META.get(activeModel).versionId(),
                        "INT8 (" + this.thermalFallbackVersionId + ")", "FP32 (" + activeModel.toUpperCase() + ")",
                        "Liquidity inference restored to FP32 routing: " + (reason != null ? reason : "Thermal/RAM normalized"),
                        true);
            }
            notifyStateChanged();
        }
    }

    public boolean isThermalFallbackActive() {
        return thermalFallbackActive;
    }

    public String getThermalFallbackVersionId() {
        return thermalFallbackVersionId;
    }

    private ModelVersion findLoadedVersion(String versionId) {
        return versionManager.getLoadedVersions().stream()
                .filter(v -> v.getVersionId().equals(versionId))
                .findFirst()
                .orElse(null);
    }

    private String resolveConfiguredPath(String versionId) {
        if (zdtConfig.getModels() != null && zdtConfig.getModels().containsKey(versionId)) {
            String p = zdtConfig.getModels().get(versionId).getPath();
            if (p != null && !p.isBlank()) return p;
        }
        return "src/main/resources/models/" + versionId + ".onnx";
    }

    private static double softmaxClass1(float[] logits) {
        if (logits == null || logits.length < 2) {
            return 0.5;
        }
        double a = logits[0];
        double b = logits[1];
        double max = Math.max(a, b);
        double ea = Math.exp(a - max);
        double eb = Math.exp(b - max);
        return eb / (ea + eb);
    }

    private double counterValue(String name) {
        try {
            for (Counter c : Metrics.globalRegistry.find(name).counters()) {
                return c.count();
            }
        } catch (Exception ignored) {}
        return 0.0;
    }
}
