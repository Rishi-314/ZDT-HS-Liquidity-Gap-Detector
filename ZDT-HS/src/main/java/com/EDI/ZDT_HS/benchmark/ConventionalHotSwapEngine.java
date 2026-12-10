package com.EDI.ZDT_HS.benchmark;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Isolated Phase 1 (Before ZDT-HS) conventional stop-the-world hot-swap engine.
 * Uses a single active OrtSession protected by a blocking ReadWriteLock:
 * during model swap, incoming inference requests are blocked or fail on SLA
 * timeout while the old session closes and the new session loads synchronously.
 */
public class ConventionalHotSwapEngine implements AutoCloseable {

    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private volatile OrtSession currentSession;
    private volatile String currentInputName;

    public double loadInitial(String modelPath, float[] warmupInput, long[] inputShape) throws Exception {
        rwLock.writeLock().lock();
        try {
            long t0 = System.nanoTime();
            closeCurrentInternal();
            OrtSession session = env.createSession(modelPath, new OrtSession.SessionOptions());
            String inputName = session.getInputNames().iterator().next();
            runWarmup(session, inputName, warmupInput, inputShape);
            this.currentSession = session;
            this.currentInputName = inputName;
            return (System.nanoTime() - t0) / 1_000_000.0;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public SwapTiming swapBlocking(String modelPath, float[] warmupInput, long[] inputShape) throws Exception {
        long swapStart = System.nanoTime();
        rwLock.writeLock().lock();
        long downtimeStart = System.nanoTime();
        try {
            closeCurrentInternal();
            long loadStart = System.nanoTime();
            OrtSession session = env.createSession(modelPath, new OrtSession.SessionOptions());
            String inputName = session.getInputNames().iterator().next();
            runWarmup(session, inputName, warmupInput, inputShape);
            double loadMs = (System.nanoTime() - loadStart) / 1_000_000.0;
            this.currentSession = session;
            this.currentInputName = inputName;
            long downtimeNanos = System.nanoTime() - downtimeStart;
            double swapMs = (System.nanoTime() - swapStart) / 1_000_000.0;
            return new SwapTiming(loadMs, swapMs, downtimeNanos);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public float[] inferWithTimeout(float[] inputData, long[] inputShape, long timeoutMs) throws Exception {
        boolean acquired = rwLock.readLock().tryLock(timeoutMs, TimeUnit.MILLISECONDS);
        if (!acquired) {
            throw new SwapBlockedTimeoutException("Inference blocked > " + timeoutMs + "ms during stop-the-world model swap");
        }
        try {
            OrtSession session = this.currentSession;
            String inputName = this.currentInputName;
            if (session == null || inputName == null) {
                throw new IllegalStateException("No active session available");
            }
            try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), inputShape);
                 OrtSession.Result res = session.run(Collections.singletonMap(inputName, tensor))) {
                Object val = res.get(0).getValue();
                if (val instanceof float[][] f2) return f2[0];
                if (val instanceof float[] f1) return f1;
                throw new IllegalStateException("Unexpected output type: " + val.getClass());
            }
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private void runWarmup(OrtSession session, String inputName, float[] warmupInput, long[] inputShape) throws Exception {
        if (warmupInput == null || inputShape == null) return;
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(warmupInput), inputShape);
             OrtSession.Result ignored = session.run(Map.of(inputName, tensor))) {
            // cold graph init warmup
        }
    }

    private void closeCurrentInternal() {
        OrtSession old = this.currentSession;
        this.currentSession = null;
        this.currentInputName = null;
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void close() {
        rwLock.writeLock().lock();
        try {
            closeCurrentInternal();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public record SwapTiming(double loadMs, double swapMs, long downtimeNanos) {}

    public static class SwapBlockedTimeoutException extends RuntimeException {
        public SwapBlockedTimeoutException(String message) {
            super(message);
        }
    }
}
