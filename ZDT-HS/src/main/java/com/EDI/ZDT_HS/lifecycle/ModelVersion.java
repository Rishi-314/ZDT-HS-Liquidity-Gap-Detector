package com.EDI.ZDT_HS.lifecycle;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

public class ModelVersion {

    public enum State {
        ACTIVE,        // accepting acquires; runs may execute
        DRAINING,      // no new acquires; existing runs still executing
        TERMINATING,   // setTerminate(true) fired; waiting for runs to return
        CLOSING,       // refcount==0; session.close() in progress
        CLOSED,        // session closed; map entry removed
        QUARANTINED    // drain deadline missed; session deliberately leaked
    }

    public static final class Lease {
        private final ModelVersion version;
        private final AtomicBoolean released = new AtomicBoolean(false);

        Lease(ModelVersion version) { this.version = version; }

        public OrtSession.RunOptions getRunOptions() { return version.runOptions; }
        public ModelVersion getVersion()             { return version; }

        public void release() {
            if (released.compareAndSet(false, true)) {
                version.doRelease();
            }
        }
    }

    private final String versionId;
    private final String instanceId;
    private final OrtSession session;
    private final OrtSession.RunOptions runOptions;
    private final OrtEnvironment environment;
    private final AtomicInteger activeRequests = new AtomicInteger(0);
    private final AtomicReference<State> state = new AtomicReference<>(State.ACTIVE);
    private volatile long terminatedAtMs;
    private final MeterRegistry registry;
    private final Consumer<ModelVersion> onClosed;
    private final Consumer<ModelVersion> onQuarantined;
    private final String modelPath;
    private final long modelFileBytes;
    private final Gauge activeRequestsGauge;
    private final Gauge retiringGauge;

    public ModelVersion(String versionId, OrtSession session, OrtEnvironment environment,
                        MeterRegistry registry, Consumer<ModelVersion> onClosed) throws OrtException {
        this(versionId, session, environment, registry, onClosed, null, null, 0L);
    }

    public ModelVersion(String versionId, OrtSession session, OrtEnvironment environment,
                        MeterRegistry registry, Consumer<ModelVersion> onClosed,
                        Consumer<ModelVersion> onQuarantined,
                        String modelPath, long modelFileBytes) throws OrtException {
        this.versionId = versionId;
        this.instanceId = UUID.randomUUID().toString();
        this.session = session;
        this.environment = environment;
        this.registry = registry;
        this.onClosed = onClosed;
        this.onQuarantined = onQuarantined;
        this.modelPath = modelPath;
        this.modelFileBytes = modelFileBytes;
        this.runOptions = new OrtSession.RunOptions();

        this.activeRequestsGauge = Gauge.builder("model.version.active.requests",
                        activeRequests, AtomicInteger::get)
                .description("In-flight inference requests per model version")
                .tag("version", versionId)
                .tag("instance", instanceId)
                .register(registry);

        this.retiringGauge = Gauge.builder("model.version.retiring",
                        () -> state.get() != State.ACTIVE ? 1 : 0)
                .description("1 if version is retiring (not ACTIVE), else 0")
                .tag("version", versionId)
                .tag("instance", instanceId)
                .register(registry);
    }

    /**
     * Acquire a lease. Increments refcount and returns a Lease that the caller
     * MUST release in a finally block. Throws if the version is not ACTIVE.
     */
    public Lease acquire() {
        State s = state.get();
        if (s != State.ACTIVE) {
            throw new IllegalStateException(
                "Version " + versionId + " is not accepting requests (state=" + s + ")");
        }
        activeRequests.incrementAndGet();
        s = state.get();
        if (s != State.ACTIVE) {
            activeRequests.decrementAndGet();
            throw new IllegalStateException(
                "Version " + versionId + " transitioned to " + s + " during acquire");
        }
        return new Lease(this);
    }

    private void doRelease() {
        int remaining = activeRequests.decrementAndGet();
        if (remaining == 0 && state.get() == State.TERMINATING) {
            transitionToClosed();
        }
    }

    /**
     * Mark this version for eviction. Transitions ACTIVE → DRAINING → TERMINATING
     * and fires setTerminate(true) on the shared RunOptions. In-flight runs
     * receive a termination error. When refcount drains to 0, session.close()
     * runs safely.
     */
    public void markForEviction() {
        if (!state.compareAndSet(State.ACTIVE, State.DRAINING)) {
            return;
        }
        if (state.compareAndSet(State.DRAINING, State.TERMINATING)) {
            terminatedAtMs = System.currentTimeMillis();
            try {
                runOptions.setTerminate(true);
            } catch (OrtException e) {
                System.err.println(">>> setTerminate failed for " + versionId + ": " + e);
            }
            if (activeRequests.get() == 0) {
                transitionToClosed();
            }
        }
    }

    private void transitionToClosed() {
        if (!state.compareAndSet(State.TERMINATING, State.CLOSING)) {
            return;   // already closing, closed, or quarantined
        }
        try {
            session.close();
            registry.counter("model.evict.count").increment();
            registry.remove(activeRequestsGauge);
            registry.remove(retiringGauge);
            try { runOptions.close(); } catch (Exception ignored) {}
            state.set(State.CLOSED);
            onClosed.accept(this);
            System.out.println(">>> Evicted model version: " + versionId
                + " [instance=" + instanceId.substring(0, 8) + "]");
        } catch (Exception e) {
            System.err.println(">>> Eviction failed for " + versionId + ": " + e);
        }
    }

    /**
     * Called periodically by the watchdog. If the version has been TERMINATING
     * longer than the drain deadline and still has active requests, quarantine
     * it — deliberately leak the session rather than risk a crash.
     */
    public void checkDrainDeadline(long deadlineMs) {
        State s = state.get();
        if (s != State.TERMINATING) return;
        if (System.currentTimeMillis() - terminatedAtMs < deadlineMs) return;
        if (activeRequests.get() == 0) {
            transitionToClosed();
            return;
        }
        if (state.compareAndSet(State.TERMINATING, State.QUARANTINED)) {
            registry.counter("model.quarantined.count").increment();
            if (onQuarantined != null) {
                try {
                    onQuarantined.accept(this);
                } catch (Exception ignored) {}
            }
            System.err.println(">>> QUARANTINED version " + versionId
                + " after " + deadlineMs + "ms drain deadline"
                + " (active requests: " + activeRequests.get() + ")"
                + " — session deliberately leaked");
        }
    }

    public OrtSession getSession()          { return session; }
    public OrtEnvironment getEnvironment()  { return environment; }
    public String getVersionId()            { return versionId; }
    public String getInstanceId()           { return instanceId; }
    public String getModelPath()            { return modelPath; }
    public long getModelFileBytes()         { return modelFileBytes; }
    public State getState()                 { return state.get(); }
    public int getActiveRequestCount()      { return activeRequests.get(); }
    public long getTerminatedAtMs()         { return terminatedAtMs; }

    /** True iff state == ACTIVE. */
    public boolean isActive()               { return state.get() == State.ACTIVE; }

    /** True iff state is ACTIVE or DRAINING (not yet terminating/closed). */
    public boolean isAlive()                { return state.get() == State.ACTIVE || state.get() == State.DRAINING; }

    /** True iff state is DRAINING or TERMINATING (in-flight runs may be aborted). */
    public boolean isRetiring()             { return state.get() == State.DRAINING || state.get() == State.TERMINATING; }

    /** Backwards-compat shim for dashboard controller. */
    public boolean isMarkedForEviction()    { return state.get() != State.ACTIVE; }
}