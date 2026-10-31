package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.service.CheckpointEvaluator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CheckpointEvaluatorTests {

    private CheckpointEvaluator evaluator;

    @BeforeEach
    void setup() {
        evaluator = new CheckpointEvaluator();
    }

    private MetricDefinitionEntity createDef(String metricId, MetricSeverity severity, boolean required) {
        MetricDefinitionEntity def = new MetricDefinitionEntity();
        def.setMetricId(metricId);
        def.setSeverity(severity);
        def.setRequired(required);
        return def;
    }

    private MetricResultEntity createResult(String metricId, MetricStatus status) {
        MetricResultEntity res = new MetricResultEntity();
        res.setMetricId(metricId);
        res.setStatus(status);
        return res;
    }

    @Test
    void testAllPassYieldsCheckpointPass() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", MetricSeverity.CRITICAL, true),
                createDef("m2", MetricSeverity.STANDARD, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.PASS),
                "m2", createResult("m2", MetricStatus.PASS)
        );

        assertEquals(MetricStatus.PASS, evaluator.evaluate(defs, results));
    }

    @Test
    void testStandardWarningYieldsCheckpointWarning() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", MetricSeverity.CRITICAL, true),
                createDef("m2", MetricSeverity.STANDARD, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.PASS),
                "m2", createResult("m2", MetricStatus.WARNING)
        );

        assertEquals(MetricStatus.WARNING, evaluator.evaluate(defs, results));
    }

    @Test
    void testCriticalFailYieldsCheckpointFail() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", MetricSeverity.CRITICAL, true),
                createDef("m2", MetricSeverity.STANDARD, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.FAIL),
                "m2", createResult("m2", MetricStatus.PASS)
        );

        assertEquals(MetricStatus.FAIL, evaluator.evaluate(defs, results));
    }

    @Test
    void testRequiredNotAssessedYieldsCheckpointWarningNotFail() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", MetricSeverity.STANDARD, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.NOT_ASSESSED)
        );

        assertEquals(MetricStatus.WARNING, evaluator.evaluate(defs, results),
                "Required metric NOT_ASSESSED makes checkpoint WARNING, not FAIL");
    }

    @Test
    void testCriticalNotAssessedYieldsCheckpointWarningNotFail() {
        List<MetricDefinitionEntity> defs = List.of(
                createDef("m1", MetricSeverity.CRITICAL, true),
                createDef("m2", MetricSeverity.STANDARD, true)
        );
        Map<String, MetricResultEntity> results = Map.of(
                "m1", createResult("m1", MetricStatus.NOT_ASSESSED),
                "m2", createResult("m2", MetricStatus.PASS)
        );

        assertEquals(MetricStatus.WARNING, evaluator.evaluate(defs, results),
                "Critical NOT_ASSESSED metric makes checkpoint WARNING, not FAIL");
    }
}
