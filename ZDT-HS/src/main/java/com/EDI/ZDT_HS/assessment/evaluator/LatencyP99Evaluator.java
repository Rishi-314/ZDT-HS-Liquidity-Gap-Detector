package com.EDI.ZDT_HS.assessment.evaluator;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

@Component
public class LatencyP99Evaluator implements MetricEvaluator {

    private static final Logger log = LoggerFactory.getLogger(LatencyP99Evaluator.class);

    private final NaiveVersionManager versionManager;

    public LatencyP99Evaluator(NaiveVersionManager versionManager) {
        this.versionManager = versionManager;
    }

    @Override
    public String metricId() {
        return "latency_p99_ms";
    }

    @Override
    public Double evaluate(String versionId) {
        ModelVersion match = versionManager.getLoadedVersions().stream()
                .filter(v -> v.getVersionId().equals(versionId))
                .findFirst()
                .orElse(null);

        if (match == null || !match.isActive()) {
            log.debug("Version {} not found or not active for latency evaluation", versionId);
            return null;
        }

        ModelVersion.Lease lease = null;
        try {
            lease = match.acquire();
        } catch (Exception e) {
            log.warn("Failed to acquire lease for latency measurement on version {}: {}",
                    versionId, e.getMessage());
            return null;
        }

        try {
            OrtSession session = match.getSession();
            OrtEnvironment env = match.getEnvironment();

            if (session == null || env == null || session.getInputNames().isEmpty()) {
                return null;
            }

            String inputName = session.getInputNames().iterator().next();
            Map<String, NodeInfo> inputInfoMap = session.getInputInfo();
            NodeInfo nodeInfo = inputInfoMap.get(inputName);

            if (nodeInfo == null || !(nodeInfo.getInfo() instanceof TensorInfo tensorInfo)) {
                return null;
            }

            long[] shape = tensorInfo.getShape();
            long[] concreteShape = new long[shape.length];
            int totalFloats = 1;
            for (int i = 0; i < shape.length; i++) {
                concreteShape[i] = shape[i] <= 0 ? 1 : shape[i];
                totalFloats *= (int) concreteShape[i];
            }

            float[] dummyInput = new float[totalFloats];
            try (OnnxTensor inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(dummyInput), concreteShape)) {
                Map<String, OnnxTensor> inputs = Collections.singletonMap(inputName, inputTensor);

                // Warmup call
                try (OrtSession.Result warmup = session.run(inputs)) {}

                // 20 timed inference calls
                long[] durationsNanos = new long[20];
                for (int i = 0; i < 20; i++) {
                    long start = System.nanoTime();
                    try (OrtSession.Result result = session.run(inputs)) {}
                    long end = System.nanoTime();
                    durationsNanos[i] = end - start;
                }

                Arrays.sort(durationsNanos);
                // 99th percentile of 20 samples -> index 19
                long p99Nanos = durationsNanos[19];
                double p99Ms = p99Nanos / 1_000_000.0;
                return Math.round(p99Ms * 100.0) / 100.0;
            }
        } catch (Exception e) {
            log.warn("Latency evaluation failed for version {}: {}", versionId, e.getMessage());
            return null;
        } finally {
            if (lease != null) {
                lease.release();
            }
        }
    }
}
