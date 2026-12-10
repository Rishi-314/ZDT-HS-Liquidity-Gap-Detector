package com.EDI.ZDT_HS.lifecycle;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.EDI.ZDT_HS.assessment.service.AssessmentGate;
import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.governance.GovernanceGate;
import com.EDI.ZDT_HS.hardware.HardwareMonitoringService;
import com.EDI.ZDT_HS.hardware.HardwareSafetyGate;
import com.EDI.ZDT_HS.service.ModelHistoryService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class NaiveVersionManager {

    private static final Logger log = LoggerFactory.getLogger(NaiveVersionManager.class);

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final ConcurrentHashMap<String, ModelVersion> versions = new ConcurrentHashMap<>();
    private final AtomicReference<String> currentVersionId = new AtomicReference<>();

    private final ZdtConfig config;
    private final MeterRegistry registry;
    private final ModelHistoryService history;
    private final GovernanceGate governanceGate;
    private final AssessmentGate assessmentGate;
    private final AuditWriter auditWriter;
    private ObjectProvider<HardwareSafetyGate> hardwareSafetyGateProvider;
    private ObjectProvider<HardwareMonitoringService> hardwareMonitoringServiceProvider;
    private final Counter loadCounter;
    private final Counter swapCounter;

    private final ScheduledExecutorService watchdog =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "eviction-watchdog");
                t.setDaemon(true);
                return t;
            });

    private final ExecutorService historyExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "history-writer");
                t.setDaemon(true);
                return t;
            });

    public NaiveVersionManager(ZdtConfig config, MeterRegistry registry,
                               ModelHistoryService history, GovernanceGate governanceGate,
                               AssessmentGate assessmentGate, AuditWriter auditWriter) {
        this.config = config;
        this.registry = registry;
        this.history = history;
        this.governanceGate = governanceGate;
        this.assessmentGate = assessmentGate;
        this.auditWriter = auditWriter;
        this.loadCounter = Counter.builder("model.load.count")
                .description("Number of model versions loaded")
                .register(registry);
        this.swapCounter = Counter.builder("model.swap.count")
                .description("Number of hot swaps performed")
                .register(registry);
    }

    @Autowired(required = false)
    public void setHardwareSafetyGateProvider(ObjectProvider<HardwareSafetyGate> provider) {
        this.hardwareSafetyGateProvider = provider;
    }

    @Autowired(required = false)
    public void setHardwareMonitoringServiceProvider(ObjectProvider<HardwareMonitoringService> provider) {
        this.hardwareMonitoringServiceProvider = provider;
    }

    private HardwareSafetyGate resolveHardwareSafetyGate() {
        return hardwareSafetyGateProvider != null ? hardwareSafetyGateProvider.getIfAvailable() : null;
    }

    private HardwareMonitoringService resolveHardwareMonitoringService() {
        return hardwareMonitoringServiceProvider != null ? hardwareMonitoringServiceProvider.getIfAvailable() : null;
    }

    @PostConstruct
    void startWatchdog() {
        int abandoned = history.markAbandonedOnStartup();
        if (abandoned > 0) {
            log.warn("History cleanup: {} abandoned entries marked", abandoned);
        }
        long interval = config.getModel().getWatchdogIntervalMs();
        watchdog.scheduleAtFixedRate(this::sweep, interval, interval, TimeUnit.MILLISECONDS);
        log.info("Watchdog started (interval={}ms, drainDeadline={}ms)",
                interval, config.getModel().getDrainDeadlineMs());
    }

    @PreDestroy
    void stopWatchdog() {
        log.info("Shutdown — stopping watchdog");
        watchdog.shutdownNow();
        try { watchdog.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        log.info("Shutdown — draining versions");
        for (ModelVersion v : versions.values()) {
            try { v.markForEviction(); } catch (Exception e) {
                log.warn("Error draining {}: {}", v.getVersionId(), e.getMessage());
            }
        }
        long deadline = System.currentTimeMillis() + config.getModel().getDrainDeadlineMs();
        while (System.currentTimeMillis() < deadline) {
            boolean allDrained = versions.values().stream()
                    .allMatch(v -> v.getActiveRequestCount() == 0
                            || v.getState() == ModelVersion.State.CLOSED
                            || v.getState() == ModelVersion.State.QUARANTINED);
            if (allDrained) break;
            try { Thread.sleep(50); } catch (InterruptedException ignored) {}
        }
        long remaining = versions.values().stream()
                .filter(v -> v.getState() != ModelVersion.State.CLOSED)
                .count();
        if (remaining > 0) {
            log.warn("Shutdown — {} version(s) did not drain cleanly", remaining);
        } else {
            log.info("Shutdown — all versions closed cleanly");
        }
        historyExecutor.shutdown();
        try { historyExecutor.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
    }

    public long getEffectiveDrainDeadlineMs() {
        HardwareMonitoringService hw = resolveHardwareMonitoringService();
        if (hw != null) {
            return hw.getEffectiveDrainDeadlineMs();
        }
        return config.getModel().getDrainDeadlineMs();
    }

    public double getCurrentClockRatio() {
        HardwareMonitoringService hw = resolveHardwareMonitoringService();
        return hw != null ? hw.getCurrentClockRatio() : 1.0;
    }

    public void sweep() {
        long effectiveDeadlineMs = getEffectiveDrainDeadlineMs();
        for (ModelVersion v : versions.values()) {
            try {
                v.checkDrainDeadline(effectiveDeadlineMs);
            } catch (Exception e) {
                log.error("Watchdog error on {}", v.getVersionId(), e);
            }
        }
    }

    public void loadVersion(String versionId, String modelPath) throws Exception {
        ModelVersion existing = versions.get(versionId);
        if (existing != null && !existing.isActive()) {
            log.warn("Overwriting non-active version {} (state={})",
                    versionId, existing.getState());
        }

        long fileBytes = resolveFileSize(modelPath);
        OrtSession session = env.createSession(modelPath, new OrtSession.SessionOptions());
        ModelVersion version;
        try {
            version = new ModelVersion(
                    versionId, session, env, registry,
                    v -> {
                        versions.remove(versionId, v);
                        historyExecutor.submit(() -> {
                            try {
                                history.recordClose(v.getVersionId(), v.getInstanceId(),
                                        v.getState().name());
                            } catch (Exception e) {
                                log.warn("Failed to record close of {}: {}",
                                        v.getVersionId(), e.getMessage());
                            }
                        });
                    },
                    v -> historyExecutor.submit(() -> {
                        try {
                            history.recordClose(v.getVersionId(), v.getInstanceId(),
                                    ModelVersion.State.QUARANTINED.name());
                            if (auditWriter != null) {
                                auditWriter.append("MODEL_QUARANTINED", v.getVersionId(), "eviction-watchdog", Map.of(
                                        "instanceId", v.getInstanceId(),
                                        "activeRequests", v.getActiveRequestCount(),
                                        "effectiveDrainDeadlineMs", getEffectiveDrainDeadlineMs()
                                ));
                            }
                        } catch (Exception e) {
                            log.warn("Failed to record quarantine of {}: {}",
                                    v.getVersionId(), e.getMessage());
                        }
                    }),
                    modelPath,
                    fileBytes
            );
        } catch (OrtException e) {
            try { session.close(); } catch (Exception ignored) {}
            throw e;
        }

        versions.put(versionId, version);
        if (existing != null && existing.isActive()) {
            existing.markForEviction();
        }
        loadCounter.increment();
        historyExecutor.submit(() -> {
            try {
                history.recordLoad(versionId, version.getInstanceId(), modelPath);
            } catch (Exception e) {
                log.warn("Failed to record load of {}: {}", versionId, e.getMessage());
            }
        });
        log.info("Loaded model version: {} from {} ({} bytes)", versionId, modelPath, fileBytes);
    }

    public void ensureLoaded(String versionId, String modelPath) throws Exception {
        ModelVersion existing = versions.get(versionId);
        if (existing != null && existing.isActive()) {
            return;
        }
        loadVersion(versionId, modelPath);
    }

    private long resolveFileSize(String modelPath) {
        if (modelPath == null || modelPath.isBlank()) return 0L;
        try {
            Path p = Paths.get(modelPath);
            if (Files.isRegularFile(p)) return Files.size(p);
        } catch (Exception ignored) {}
        return 0L;
    }

    public ModelVersion.Lease acquireVersion(String versionId) {
        if (versionId == null) {
            throw new IllegalArgumentException("versionId must not be null");
        }
        ModelVersion version = versions.get(versionId);
        if (version == null) {
            throw new IllegalStateException("Version not loaded: " + versionId);
        }
        return version.acquire();
    }

    public void hotSwapSlot(String versionId, String modelPath) throws Exception {
        governanceGate.assertCanSwap(versionId);
        assessmentGate.assertCanSwap(versionId);
        HardwareSafetyGate hwGate = resolveHardwareSafetyGate();
        if (hwGate != null) {
            hwGate.assertCanSwap(versionId, false);
        }
        ModelVersion previous = versions.get(versionId);
        String prevInstance = previous != null ? previous.getInstanceId().substring(0, 8) : null;
        loadVersion(versionId, modelPath);
        swapCounter.increment();
        String fromLabel = prevInstance != null ? versionId + "@" + prevInstance : null;
        try {
            history.recordSwap(fromLabel, versionId);
        } catch (Exception e) {
            log.warn("Failed to record slot swap: {}", e.getMessage());
        }
        if (auditWriter != null) {
            auditWriter.append("SWAP_COMPLETED", versionId, "system", Map.of(
                    "fromVersion", fromLabel != null ? fromLabel : "",
                    "toVersion", versionId,
                    "mode", "SLOT_HOT_SWAP",
                    "effectiveDrainDeadlineMs", getEffectiveDrainDeadlineMs()
            ));
        }
    }

    /**
     * Cold-start initial activation when no current model is set yet.
     */
    public void activateInitial(String versionId) {
        if (currentVersionId.get() != null) {
            swapTo(versionId);
            return;
        }
        ModelVersion target = versions.get(versionId);
        if (target == null || !target.isActive()) {
            throw new IllegalStateException("Initial version not loaded/active: " + versionId);
        }
        if (currentVersionId.compareAndSet(null, versionId)) {
            swapCounter.increment();
            try {
                history.recordSwap(null, versionId);
            } catch (Exception e) {
                log.warn("Failed to record initial activation: {}", e.getMessage());
            }
            if (auditWriter != null) {
                auditWriter.append("SWAP_COMPLETED", versionId, "system:bootstrap", Map.of(
                        "fromVersion", "",
                        "toVersion", versionId,
                        "mode", "STARTUP_INITIAL"
                ));
            }
        }
    }

    public void swapTo(String versionId) {
        executeSwap(versionId, false, "NORMAL");
    }

    public void swapToSelfHealing(String versionId, String mode) {
        executeSwap(versionId, true, mode != null ? mode : "SELF_HEALING_INT8");
    }

    private void executeSwap(String versionId, boolean isSelfHealing, String mode) {
        ModelVersion target = versions.get(versionId);
        if (target == null) {
            throw new IllegalArgumentException("Version not loaded: " + versionId);
        }
        if (!target.isActive()) {
            throw new IllegalStateException(
                    "Version " + versionId + " is not active (state=" + target.getState() + ")");
        }
        governanceGate.assertCanSwap(versionId);
        assessmentGate.assertCanSwap(versionId);
        HardwareSafetyGate hwGate = resolveHardwareSafetyGate();
        if (hwGate != null) {
            hwGate.assertCanSwap(versionId, isSelfHealing);
        }

        String previousId = currentVersionId.getAndSet(versionId);
        if (previousId != null && previousId.equals(versionId)) return;
        swapCounter.increment();
        log.info("Swapped current version ({}): {} -> {}", mode, previousId, versionId);
        try {
            history.recordSwap(previousId, versionId);
        } catch (Exception e) {
            log.warn("Failed to record swap: {}", e.getMessage());
        }
        if (auditWriter != null) {
            auditWriter.append("SWAP_COMPLETED", versionId, isSelfHealing ? "system:self-healing" : "system", Map.of(
                    "fromVersion", previousId != null ? previousId : "",
                    "toVersion", versionId,
                    "mode", mode,
                    "effectiveDrainDeadlineMs", getEffectiveDrainDeadlineMs()
            ));
        }
        if (previousId != null && !previousId.equals(versionId)) {
            ModelVersion previous = versions.get(previousId);
            if (previous != null) {
                previous.markForEviction();
            }
        }
    }

    public void retireVersion(String versionId) {
        if (versionId == null || versionId.isBlank()) {
            throw new IllegalArgumentException("versionId must not be empty");
        }
        if (versionId.equals(currentVersionId.get())) {
            throw new IllegalStateException("Cannot retire the active current version " + versionId + "; swap away first");
        }
        ModelVersion mv = versions.get(versionId);
        if (mv == null) {
            throw new IllegalArgumentException("Version not loaded: " + versionId);
        }
        mv.markForEviction();
        if (auditWriter != null) {
            auditWriter.append("MODEL_RETIRE_REQUESTED", versionId, "operator", Map.of(
                    "instanceId", mv.getInstanceId(),
                    "state", mv.getState().name()
            ));
        }
    }

    public Map<String, Object> evaluateThreeGates(String versionId) {
        GovernanceGate.GateResult g1 = governanceGate.evaluate(versionId);
        AssessmentGate.GateResult g2 = assessmentGate.evaluate(versionId);
        HardwareSafetyGate hwGate = resolveHardwareSafetyGate();
        HardwareSafetyGate.GateResult g3 = hwGate != null
                ? hwGate.evaluate(versionId, false)
                : new HardwareSafetyGate.GateResult(true, "UNAVAILABLE", "Hardware gate not wired", null);

        ModelVersion mv = versions.get(versionId);
        boolean runtimeReady = mv != null && mv.isActive();

        Map<String, Object> gate1 = new LinkedHashMap<>();
        gate1.put("name", "Two-Person Governance Approval");
        gate1.put("passed", g1.passed());
        gate1.put("status", g1.status());
        gate1.put("reason", g1.reason());
        gate1.put("details", g1.details());

        Map<String, Object> gate2 = new LinkedHashMap<>();
        gate2.put("name", "Quality & Assessment Threshold");
        gate2.put("passed", g2.passed());
        gate2.put("status", g2.status());
        gate2.put("reason", g2.reason());
        gate2.put("details", g2.details());

        Map<String, Object> gate3 = new LinkedHashMap<>();
        gate3.put("name", "Hardware Thermal & RAM Safety");
        gate3.put("passed", g3.passed());
        gate3.put("status", g3.status());
        gate3.put("reason", g3.reason());
        if (g3.evaluation() != null) {
            gate3.put("evaluation", g3.evaluation());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("versionId", versionId);
        out.put("runtimeLoaded", mv != null);
        out.put("runtimeState", mv != null ? mv.getState().name() : "UNLOADED");
        out.put("allGatesPassed", runtimeReady && g1.passed() && g2.passed() && g3.passed());
        out.put("gate1Governance", gate1);
        out.put("gate2Quality", gate2);
        out.put("gate3Hardware", gate3);
        out.put("effectiveDrainDeadlineMs", getEffectiveDrainDeadlineMs());
        out.put("cpuClockRatio", getCurrentClockRatio());
        return out;
    }

    public ModelVersion.Lease acquireCurrent() {
        String id = currentVersionId.get();
        if (id == null) {
            throw new IllegalStateException("No active model version set");
        }
        ModelVersion version = versions.get(id);
        if (version == null) {
            throw new IllegalStateException("Current version not found: " + id);
        }
        return version.acquire();
    }

    public String getCurrentVersionId() { return currentVersionId.get(); }
    public Set<String> getLoadedVersionIds() { return versions.keySet(); }
    public java.util.Collection<ModelVersion> getLoadedVersions() {
        return new java.util.ArrayList<>(versions.values());
    }
}
