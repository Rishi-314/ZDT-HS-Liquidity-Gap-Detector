package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.service.MetricStatusResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MetricStatusResolverTests {

    private MetricStatusResolver resolver;

    @BeforeEach
    void setup() {
        resolver = new MetricStatusResolver();
    }

    private MetricDefinitionEntity createDef(MetricDirection direction, Double warn, Double fail) {
        MetricDefinitionEntity def = new MetricDefinitionEntity();
        def.setMetricId("test_metric");
        def.setDirection(direction);
        def.setWarnBound(warn);
        def.setFailBound(fail);
        def.setWeight(1.0);
        def.setSeverity(MetricSeverity.STANDARD);
        def.setRequired(true);
        def.setEvidenceMode(EvidenceProvenance.SUBMITTED);
        return def;
    }

    @Test
    void testHigherBetterBoundaries() {
        MetricDefinitionEntity def = createDef(MetricDirection.HIGHER_BETTER, 0.90, 0.80);

        assertEquals(MetricStatus.PASS, resolver.resolve(def, 0.95));
        assertEquals(MetricStatus.PASS, resolver.resolve(def, 0.90), "warnBound is inclusive for PASS");
        assertEquals(MetricStatus.WARNING, resolver.resolve(def, 0.85));
        assertEquals(MetricStatus.WARNING, resolver.resolve(def, 0.80), "failBound is inclusive for WARNING");
        assertEquals(MetricStatus.FAIL, resolver.resolve(def, 0.79), "Below failBound is FAIL");
    }

    @Test
    void testLowerBetterBoundaries() {
        MetricDefinitionEntity def = createDef(MetricDirection.LOWER_BETTER, 0.05, 0.10);

        assertEquals(MetricStatus.PASS, resolver.resolve(def, 0.02));
        assertEquals(MetricStatus.PASS, resolver.resolve(def, 0.05), "warnBound is inclusive for PASS");
        assertEquals(MetricStatus.WARNING, resolver.resolve(def, 0.08));
        assertEquals(MetricStatus.WARNING, resolver.resolve(def, 0.10), "failBound is inclusive for WARNING");
        assertEquals(MetricStatus.FAIL, resolver.resolve(def, 0.11), "Above failBound is FAIL");
    }

    @Test
    void testBinaryMetricNullBounds() {
        MetricDefinitionEntity def = createDef(MetricDirection.HIGHER_BETTER, null, null);

        assertEquals(MetricStatus.PASS, resolver.resolve(def, 1.0));
        assertEquals(MetricStatus.PASS, resolver.resolve(def, 0.5));
        assertEquals(MetricStatus.FAIL, resolver.resolve(def, 0.49));
        assertEquals(MetricStatus.FAIL, resolver.resolve(def, 0.0));
    }

    @Test
    void testNullValueReturnsNotAssessed() {
        MetricDefinitionEntity def = createDef(MetricDirection.HIGHER_BETTER, 0.90, 0.80);
        assertEquals(MetricStatus.NOT_ASSESSED, resolver.resolve(def, null));
    }
}
