package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.service.RiskClassifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RiskClassifierTests {

    private RiskClassifier classifier;

    @BeforeEach
    void setup() {
        classifier = new RiskClassifier();
    }

    private MetricDefinitionEntity createDef(String metricId, MetricSeverity severity) {
        MetricDefinitionEntity def = new MetricDefinitionEntity();
        def.setMetricId(metricId);
        def.setSeverity(severity);
        def.setWeight(1.0);
        def.setRequired(true);
        return def;
    }

    private MetricResultEntity createResult(String metricId, MetricStatus status) {
        MetricResultEntity res = new MetricResultEntity();
        res.setMetricId(metricId);
        res.setStatus(status);
        return res;
    }

    @Test
    void testCriticalMetricFailYieldsCriticalRisk() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("crit1", MetricSeverity.CRITICAL),
                createDef("std1", MetricSeverity.STANDARD)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "crit1", createResult("crit1", MetricStatus.FAIL),
                "std1", createResult("std1", MetricStatus.PASS)
        );

        RiskClass risk = classifier.classify(95.0, 95.0, defs, results);
        assertEquals(RiskClass.CRITICAL, risk, "Any CRITICAL metric FAIL must yield CRITICAL risk");
    }

    @Test
    void testCriticalMetricNotAssessedYieldsHighRisk() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("crit1", MetricSeverity.CRITICAL),
                createDef("std1", MetricSeverity.STANDARD)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "crit1", createResult("crit1", MetricStatus.NOT_ASSESSED),
                "std1", createResult("std1", MetricStatus.PASS)
        );

        RiskClass risk = classifier.classify(95.0, 95.0, defs, results);
        assertEquals(RiskClass.HIGH, risk, "Critical metric NOT_ASSESSED must yield HIGH risk");
    }

    @Test
    void testLowScoreYieldsMediumRisk() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("std1", MetricSeverity.STANDARD)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "std1", createResult("std1", MetricStatus.WARNING)
        );

        RiskClass risk = classifier.classify(60.0, 90.0, defs, results);
        assertEquals(RiskClass.MEDIUM, risk, "complianceScore < 70 must yield MEDIUM risk");
    }

    @Test
    void testLowCompletenessYieldsMediumRisk() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("std1", MetricSeverity.STANDARD)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "std1", createResult("std1", MetricStatus.PASS)
        );

        RiskClass risk = classifier.classify(90.0, 60.0, defs, results);
        assertEquals(RiskClass.MEDIUM, risk, "completenessPct < 70 must yield MEDIUM risk");
    }

    @Test
    void testAllPassYieldsLowRisk() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("crit1", MetricSeverity.CRITICAL),
                createDef("std1", MetricSeverity.STANDARD)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "crit1", createResult("crit1", MetricStatus.PASS),
                "std1", createResult("std1", MetricStatus.PASS)
        );

        RiskClass risk = classifier.classify(90.0, 90.0, defs, results);
        assertEquals(RiskClass.LOW, risk, "Score >= 70, completeness >= 70, and no critical issues yields LOW risk");
    }
}
