package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.MetricDefinitionEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricResultEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricSeverity;
import com.EDI.ZDT_HS.assessment.domain.MetricStatus;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class CheckpointEvaluator {

    public MetricStatus evaluate(List<MetricDefinitionEntity> checkpointMetrics,
                                 Map<String, MetricResultEntity> results) {
        boolean hasWarningOrMissing = false;

        // Check for CRITICAL FAIL first
        for (MetricDefinitionEntity def : checkpointMetrics) {
            MetricResultEntity res = results.get(def.getMetricId());
            MetricStatus status = res != null ? res.getStatus() : MetricStatus.NOT_ASSESSED;

            if (def.getSeverity() == MetricSeverity.CRITICAL && status == MetricStatus.FAIL) {
                return MetricStatus.FAIL;
            }

            if (status == MetricStatus.WARNING || (def.getSeverity() == MetricSeverity.STANDARD && status == MetricStatus.FAIL)) {
                hasWarningOrMissing = true;
            }

            if (def.isRequired() && (status == MetricStatus.NOT_ASSESSED || status == null)) {
                hasWarningOrMissing = true;
            }
        }

        return hasWarningOrMissing ? MetricStatus.WARNING : MetricStatus.PASS;
    }
}
