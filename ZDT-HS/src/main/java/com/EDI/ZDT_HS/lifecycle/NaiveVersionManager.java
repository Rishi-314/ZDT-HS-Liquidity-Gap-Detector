package com.EDI.ZDT_HS.lifecycle;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

@Component
public class NaiveVersionManager {

    /** Time after which a TERMINATING version that still has active requests is quarantined. */
    public static final long DRAIN_DEADLINE_MS = 5000L;

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final ConcurrentHashMap<String, ModelVersion> versions = new ConcurrentHashMap<>();
    private final AtomicReference<String> currentVersionId = new AtomicReference<>();

    private final MeterRegistry registry;
    private final Counter loadCounter;
    private final Counter swapCounter;

    private final ScheduledExecutorService watchdog =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "eviction-watchdog");
                t.setDaemon(true);
                return t;
            });

    public NaiveVersionManager(MeterRegistry registry) {
        this.registry = registry;
        this.loadCounter = Counter.builder("model.load.count")
                .description("Number of model versions loaded")
                .register(registry);
        this.swapCounter = Counter.builder("model.swap.count")
                .description("Number of hot swaps performed")
                .register(registry);
    }

    @PostConstruct
    void startWatchdog() {
        // Sweep every 500ms; quarantine check runs on every sweep
        watchdog.scheduleAtFixedRate(this::sweep, 500, 500, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stopWatchdog() {
        watchdog.shutdownNow();
    }

    private void sweep() {
        for (ModelVersion v : versions.values()) {
            try {
                v.checkDrainDeadline(DRAIN_DEADLINE_MS);
            } catch (Exception e) {
                System.err.println(">>> Watchdog error on " + v.getVersionId() + ": " + e.getMessage());
            }
        }
    }

    public void loadVersion(String versionId, String modelPath) throws Exception {
        ModelVersion existing = versions.get(versionId);
        if (existing != null && !existing.isActive()) {
            System.err.println(">>> WARNING: overwriting non-active version " + versionId
                + " (state=" + existing.getState() + ")");
        }

        OrtSession session = env.createSession(modelPath, new OrtSession.SessionOptions());
        ModelVersion version;
        try {
            version = new ModelVersion(versionId, session, env, registry,
                    v -> versions.remove(versionId, v));
        } catch (OrtException e) {
            try { session.close(); } catch (Exception ignored) {}
            throw e;
        }

        versions.put(versionId, version);
        loadCounter.increment();
        System.out.println(">>> Loaded model version: " + versionId + " from " + modelPath);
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
        String previousId = currentVersionId.getAndSet(versionId);
        swapCounter.increment();
        System.out.println(">>> Swapped current version: " + previousId + " -> " + versionId);
        if (previousId != null && !previousId.equals(versionId)) {
            ModelVersion previous = versions.get(previousId);
            if (previous != null) {
                previous.markForEviction();
            }
        }
    }

    /**
     * Acquire the current version. Caller MUST release the returned lease in a
     * finally block. Throws if the current version is not ACTIVE.
     */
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