package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.service.ComplianceScorer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ComplianceScorerTests {

    private ComplianceScorer scorer;

    @BeforeEach
    void setup() {
        scorer = new ComplianceScorer();
    }

    private MetricDefinitionEntity createDef(String metricId, double weight, boolean required) {
        MetricDefinitionEntity def = new MetricDefinitionEntity();
        def.setMetricId(metricId);
        def.setWeight(weight);
        def.setRequired(required);
        def.setSeverity(MetricSeverity.STANDARD);
        return def;
    }

    private MetricResultEntity createResult(String metricId, MetricStatus status) {
        MetricResultEntity res = new MetricResultEntity();
        res.setMetricId(metricId);
        res.setStatus(status);
        res.setProvenance(status == MetricStatus.NOT_ASSESSED ? EvidenceProvenance.NOT_ASSESSED : EvidenceProvenance.SUBMITTED);
        return res;
    }

    @Test
    void testAllMetricsPass() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", 1.0, true),
                createDef("m2", 1.0, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.PASS),
                "m2", createResult("m2", MetricStatus.PASS)
        );

        ComplianceScorer.ScoreResult score = scorer.calculate(defs, results);
        assertEquals(100.0, score.complianceScore());
        assertEquals(100.0, score.completenessPct());
    }

    @Test
    void testAllMetricsNotAssessed() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", 1.0, true),
                createDef("m2", 1.0, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.NOT_ASSESSED),
                "m2", createResult("m2", MetricStatus.NOT_ASSESSED)
        );

        ComplianceScorer.ScoreResult score = scorer.calculate(defs, results);
        assertEquals(0.0, score.complianceScore());
        assertEquals(0.0, score.completenessPct());
    }

    @Test
    void testHalfAssessed() {
        List<MetricDefinitionEntity> defs = new ArrayList<>();
        Map<String, MetricResultEntity> results = new HashMap<>();

        for (int i = 1; i <= 10; i++) {
            defs.add(createDef("m" + i, 1.0, true));
            if (i <= 5) {
                results.put("m" + i, createResult("m" + i, MetricStatus.PASS));
            } else {
                results.put("m" + i, createResult("m" + i, MetricStatus.NOT_ASSESSED));
            }
        }

        ComplianceScorer.ScoreResult score = scorer.calculate(defs, results);
        assertEquals(100.0, score.complianceScore());
        assertEquals(50.0, score.completenessPct());
    }

    @Test
    void testMixedWeightsWithWarning() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", 2.0, true), // weight 2.0
                createDef("m2", 1.0, true)  // weight 1.0
        );
        // m1 has WARNING (factor 0.5 * 2.0 = 1.0), m2 has PASS (factor 1.0 * 1.0 = 1.0)
        // total assessed weight = 3.0, total score numerator = 2.0. score = 2.0 / 3.0 * 100 = 66.7
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.WARNING),
                "m2", createResult("m2", MetricStatus.PASS)
        );

        ComplianceScorer.ScoreResult score = scorer.calculate(defs, results);
        assertEquals(66.7, score.complianceScore());
        assertEquals(100.0, score.completenessPct());
    }

    @Test
    void testCriticalMetricNotAssessedDoesNotCountInComplianceNumerator() {
        MetricDefinitionEntity m1 = createDef("m1", 1.0, true);
        m1.setSeverity(MetricSeverity.CRITICAL);
        MetricDefinitionEntity m2 = createDef("m2", 1.0, true);
        m2.setSeverity(MetricSeverity.STANDARD);

        List<MetricDefinitionEntity> defs = List.of(m1, m2);
        // m1 is NOT_ASSESSED, m2 is PASS
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.NOT_ASSESSED),
                "m2", createResult("m2", MetricStatus.PASS)
        );

        ComplianceScorer.ScoreResult score = scorer.calculate(defs, results);
        // numerator = 1.0, assessedWeight = 1.0 -> 100% score for the assessed metric, but 50% completeness
        assertEquals(100.0, score.complianceScore());
        assertEquals(50.0, score.completenessPct());
    }
}
