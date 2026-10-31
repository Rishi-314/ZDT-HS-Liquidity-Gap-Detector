package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ModelLoadsEvaluator implements MetricEvaluator {

    private static final Logger log = LoggerFactory.getLogger(ModelLoadsEvaluator.class);

    private final NaiveVersionManager versionManager;

    public ModelLoadsEvaluator(NaiveVersionManager versionManager) {
        this.versionManager = versionManager;
    }

    @Override
    public String metricId() {
        return "model_loads";
    }

    @Override
    public Double evaluate(String versionId) {
        try {
            ModelVersion match = versionManager.getLoadedVersions().stream()
                    .filter(v -> v.getVersionId().equals(versionId))
                    .findFirst()
                    .orElse(null);

            if (match == null) {
                log.debug("Version {} not found in loaded versions", versionId);
                return 0.0;
            }

            if (match.getSession() != null &&
                    (match.getState() == ModelVersion.State.ACTIVE || match.getState() == ModelVersion.State.DRAINING)) {
                return 1.0;
            }

            return 0.0;
        } catch (Exception e) {
            log.warn("Model loads evaluation failed for version {}: {}", versionId, e.getMessage());
            return null;
        }
    }
}
