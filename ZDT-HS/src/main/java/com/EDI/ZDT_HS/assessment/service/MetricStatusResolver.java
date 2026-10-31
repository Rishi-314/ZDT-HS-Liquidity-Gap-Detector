package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.MetricDefinitionEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricDirection;
import com.EDI.ZDT_HS.assessment.domain.MetricStatus;
import org.springframework.stereotype.Component;

@Component
public class MetricStatusResolver {

    public MetricStatus resolve(MetricDefinitionEntity def, Double value) {
        if (value == null) {
            return MetricStatus.NOT_ASSESSED;
        }

        Double warnBound = def.getWarnBound();
        Double failBound = def.getFailBound();

        // Binary metric (both bounds null, e.g., file_integrity, model_loads)
        if (warnBound == null && failBound == null) {
            return value >= 0.5 ? MetricStatus.PASS : MetricStatus.FAIL;
        }

        if (def.getDirection() == MetricDirection.HIGHER_BETTER) {
            if (warnBound != null && value >= warnBound) {
                return MetricStatus.PASS;
            }
            if (failBound != null && value >= failBound) {
                return MetricStatus.WARNING;
            }
            if (failBound != null && value < failBound) {
                return MetricStatus.FAIL;
            }
            // If warnBound is present but failBound is null and value < warnBound
            return MetricStatus.WARNING;
        } else { // LOWER_BETTER
            if (warnBound != null && value <= warnBound) {
                return MetricStatus.PASS;
            }
            if (failBound != null && value <= failBound) {
                return MetricStatus.WARNING;
            }
            if (failBound != null && value > failBound) {
                return MetricStatus.FAIL;
            }
            // If warnBound is present but failBound is null and value > warnBound
            return MetricStatus.WARNING;
        }
    }
}
