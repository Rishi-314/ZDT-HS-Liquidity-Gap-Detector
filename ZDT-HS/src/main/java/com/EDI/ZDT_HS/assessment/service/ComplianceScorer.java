package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.MetricDefinitionEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricResultEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricStatus;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class ComplianceScorer {

    public record ScoreResult(double complianceScore, double completenessPct) {}

    public ScoreResult calculate(List<MetricDefinitionEntity> definitions,
                                 Map<String, MetricResultEntity> results) {
        double weightedScoreSum = 0.0;
        double assessedWeightSum = 0.0;
        double requiredWeightSum = 0.0;

        for (MetricDefinitionEntity def : definitions) {
            double weight = def.getWeight();
            if (def.isRequired()) {
                requiredWeightSum += weight;
            }

            MetricResultEntity res = results.get(def.getMetricId());
            MetricStatus status = res != null ? res.getStatus() : MetricStatus.NOT_ASSESSED;

            if (status != null && status != MetricStatus.NOT_ASSESSED) {
                assessedWeightSum += weight;
                double factor = switch (status) {
                    case PASS -> 1.0;
                    case WARNING -> 0.5;
                    case FAIL, NOT_ASSESSED -> 0.0;
                };
                weightedScoreSum += factor * weight;
            }
        }

        double rawScore = assessedWeightSum > 0.0
                ? (weightedScoreSum / assessedWeightSum) * 100.0
                : 0.0;

        double rawCompleteness = requiredWeightSum > 0.0
                ? (assessedWeightSum / requiredWeightSum) * 100.0
                : 0.0;

        if (rawCompleteness > 100.0) {
            rawCompleteness = 100.0;
        }

        double score = Math.round(rawScore * 10.0) / 10.0;
        double completeness = Math.round(rawCompleteness * 10.0) / 10.0;

        return new ScoreResult(score, completeness);
    }
}
