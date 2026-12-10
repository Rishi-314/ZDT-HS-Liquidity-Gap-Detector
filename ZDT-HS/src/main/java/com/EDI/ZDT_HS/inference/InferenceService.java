package com.EDI.ZDT_HS.inference;

import java.nio.FloatBuffer;
import java.util.Collections;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

@Service
public class InferenceService {

    private final NaiveVersionManager versionManager;

    public InferenceService(NaiveVersionManager versionManager) {
        this.versionManager = versionManager;
    }

    public float[] infer(float[] inputData, long[] inputShape) throws Exception {
        return infer(inputData, inputShape, 0L);
    }

    public float[] infer(float[] inputData, long[] inputShape, long sleepMs) throws Exception {
        return inferWithLease(versionManager.acquireCurrent(), inputData, inputShape, sleepMs);
    }

    /** Run inference against a specific loaded model version using ZDT-HS lease pinning. */
    public float[] inferVersion(String versionId, float[] inputData, long[] inputShape) throws Exception {
        return inferWithLease(versionManager.acquireVersion(versionId), inputData, inputShape, 0L);
    }

    private float[] inferWithLease(ModelVersion.Lease lease, float[] inputData, long[] inputShape, long sleepMs) throws Exception {
        ModelVersion version = lease.getVersion();
        try {
            OrtEnvironment env = version.getEnvironment();
            OrtSession session = version.getSession();
            String inputName = session.getInputNames().iterator().next();

            if (sleepMs > 0) {
                // Real inference in a loop, not synthetic sleep.
                // setTerminate fires between run() calls, so this responds correctly.
                long deadline = System.currentTimeMillis() + sleepMs;
                OrtSession.RunOptions opts = lease.getRunOptions();
                try (OnnxTensor inputTensor = OnnxTensor.createTensor(
                        env, FloatBuffer.wrap(inputData), inputShape)) {
                    Map<String, OnnxTensor> inputs = Collections.singletonMap(inputName, inputTensor);
                    while (System.currentTimeMillis() < deadline) {
                        try (OrtSession.Result r = session.run(
                                inputs, session.getOutputNames(), opts)) {
                            // one iteration; check deadline
                        }
                    }
                }
                // Fall through to a fresh run for the actual result.
            }

            try (OnnxTensor inputTensor = OnnxTensor.createTensor(
                    env, FloatBuffer.wrap(inputData), inputShape)) {

                Map<String, OnnxTensor> inputs = Collections.singletonMap(inputName, inputTensor);

                try (OrtSession.Result result = session.run(inputs)) {
                    Object value = result.get(0).getValue();
                    if (value instanceof float[][] f2) return f2[0];
                    if (value instanceof float[]  f1) return f1;
                    throw new IllegalStateException(
                            "Unexpected output type: " + value.getClass());
                }
            }
        } catch (OrtException e) {
            ModelVersion.State s = version.getState();
            if (s == ModelVersion.State.DRAINING
                    || s == ModelVersion.State.TERMINATING
                    || s == ModelVersion.State.QUARANTINED
                    || s == ModelVersion.State.CLOSING
                    || s == ModelVersion.State.CLOSED) {
                throw new ModelRetiredException(
                        version.getVersionId(),
                        versionManager.getCurrentVersionId());
            }
            throw e;
        } catch (IllegalStateException e) {
            ModelVersion.State s = version.getState();
            if (s != ModelVersion.State.ACTIVE) {
                throw new ModelRetiredException(
                        version.getVersionId(),
                        versionManager.getCurrentVersionId());
            }
            throw e;
        } finally {
            lease.release();
        }
    }
}