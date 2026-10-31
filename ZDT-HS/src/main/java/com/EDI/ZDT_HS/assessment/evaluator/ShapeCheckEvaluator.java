package com.EDI.ZDT_HS.assessment.evaluator;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Map;

@Component
public class ShapeCheckEvaluator implements MetricEvaluator {

    private static final Logger log = LoggerFactory.getLogger(ShapeCheckEvaluator.class);

    private final GovernedVersionRepository governedVersionRepo;
    private final NaiveVersionManager versionManager;

    public ShapeCheckEvaluator(GovernedVersionRepository governedVersionRepo,
                               NaiveVersionManager versionManager) {
        this.governedVersionRepo = governedVersionRepo;
        this.versionManager = versionManager;
    }

    @Override
    public String metricId() {
        return "input_shape_match";
    }

    @Override
    public Double evaluate(String versionId) {
        try {
            GovernedVersionEntity entity = governedVersionRepo.findById(versionId).orElse(null);
            if (entity == null || entity.getInputShape() == null || entity.getInputShape().isBlank()) {
                log.debug("No registered expected input shape for version {}", versionId);
                return null;
            }

            ModelVersion match = versionManager.getLoadedVersions().stream()
                    .filter(v -> v.getVersionId().equals(versionId))
                    .findFirst()
                    .orElse(null);

            if (match == null || match.getSession() == null) {
                log.debug("Version {} not loaded or has no active session", versionId);
                return 0.0;
            }

            String actualShape = extractShape(match.getSession().getInputInfo());
            if (actualShape == null) {
                return 0.0;
            }

            if (entity.getInputShape().trim().equalsIgnoreCase(actualShape.trim())) {
                return 1.0;
            } else {
                log.warn("Input shape mismatch for {}: expected {}, got {}",
                        versionId, entity.getInputShape(), actualShape);
                return 0.0;
            }
        } catch (Exception e) {
            log.warn("Shape check evaluation failed for version {}: {}", versionId, e.getMessage());
            return null;
        }
    }

    private String extractShape(Map<String, NodeInfo> infoMap) {
        if (infoMap == null || infoMap.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (var entry : infoMap.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(entry.getKey()).append(": ");
            if (entry.getValue().getInfo() instanceof TensorInfo ti) {
                sb.append(Arrays.toString(ti.getShape()));
            } else {
                sb.append(entry.getValue().getInfo().toString());
            }
        }
        String s = sb.toString();
        return s.length() > 120 ? s.substring(0, 120) : s;
    }
}
