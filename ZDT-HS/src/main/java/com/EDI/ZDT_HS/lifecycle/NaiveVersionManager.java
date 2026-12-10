package com.EDI.ZDT_HS.lifecycle;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.EDI.ZDT_HS.assessment.service.AssessmentGate;
import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.governance.GovernanceGate;
import com.EDI.ZDT_HS.service.ModelHistoryService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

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
                               AssessmentGate assessmentGate) {
        this.config = config;
        this.registry = registry;
        this.history = history;
        this.governanceGate = governanceGate;
        this.assessmentGate = assessmentGate;
        this.loadCounter = Counter.builder("model.load.count")
                .description("Number of model versions loaded")
                .register(registry);
        this.swapCounter = Counter.builder("model.swap.count")
                .description("Number of hot swaps performed")
                .register(registry);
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

    private void sweep() {
        for (ModelVersion v : versions.values()) {
            try {
                v.checkDrainDeadline(config.getModel().getDrainDeadlineMs());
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

        OrtSession session = env.createSession(modelPath, new OrtSession.SessionOptions());
        ModelVersion version;
        try {
            version = new ModelVersion(versionId, session, env, registry,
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
                    });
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
        log.info("Loaded model version: {} from {}", versionId, modelPath);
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
        ModelVersion previous = versions.get(versionId);
        String prevInstance = previous != null ? previous.getInstanceId().substring(0, 8) : null;
        loadVersion(versionId, modelPath);
        swapCounter.increment();
        try {
            history.recordSwap(prevInstance != null ? versionId + "@" + prevInstance : null, versionId);
        } catch (Exception e) {
            log.warn("Failed to record slot swap: {}", e.getMessage());
        }
    }

    public void swapTo(String versionId) {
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
        String previousId = currentVersionId.getAndSet(versionId);
        if (previousId != null && previousId.equals(versionId)) return;
        swapCounter.increment();
        log.info("Swapped current version: {} -> {}", previousId, versionId);
        try {
            history.recordSwap(previousId, versionId);
        } catch (Exception e) {
            log.warn("Failed to record swap: {}", e.getMessage());
        }
        if (previousId != null && !previousId.equals(versionId)) {
            ModelVersion previous = versions.get(previousId);
            if (previous != null) {
                previous.markForEviction();
            }
        }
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
