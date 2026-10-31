package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.MetricDefinitionEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricResultEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricSeverity;
import com.EDI.ZDT_HS.assessment.domain.MetricStatus;
import com.EDI.ZDT_HS.assessment.domain.RiskClass;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class RiskClassifier {

    public RiskClass classify(double complianceScore, double completenessPct,
                              List<MetricDefinitionEntity> definitions,
                              Map<String, MetricResultEntity> results) {
        // 1. CRITICAL if any CRITICAL metric has status FAIL
        for (MetricDefinitionEntity def : definitions) {
            if (def.getSeverity() == MetricSeverity.CRITICAL) {
                MetricResultEntity res = results.get(def.getMetricId());
                MetricStatus status = res != null ? res.getStatus() : MetricStatus.NOT_ASSESSED;
                if (status == MetricStatus.FAIL) {
                    return RiskClass.CRITICAL;
                }
            }
        }

        // 2. HIGH if any CRITICAL metric is NOT_ASSESSED
        for (MetricDefinitionEntity def : definitions) {
            if (def.getSeverity() == MetricSeverity.CRITICAL) {
                MetricResultEntity res = results.get(def.getMetricId());
                MetricStatus status = res != null ? res.getStatus() : MetricStatus.NOT_ASSESSED;
                if (status == null || status == MetricStatus.NOT_ASSESSED) {
                    return RiskClass.HIGH;
                }
            }
        }

        // 3. MEDIUM if complianceScore < 70 OR completenessPct < 70
        if (complianceScore < 70.0 || completenessPct < 70.0) {
            return RiskClass.MEDIUM;
        }

        // 4. LOW otherwise
        return RiskClass.LOW;
    }
}
