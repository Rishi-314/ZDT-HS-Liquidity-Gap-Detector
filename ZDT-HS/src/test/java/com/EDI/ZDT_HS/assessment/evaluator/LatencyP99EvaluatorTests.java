package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class LatencyP99EvaluatorTests {

    @Autowired
    private LatencyP99Evaluator evaluator;

    @Autowired
    private NaiveVersionManager versionManager;

    @Test
    void testLoadedActiveVersionReturnsPositiveLatency() {
        // v2 is activated on bootstrap
        String currentVersion = versionManager.getCurrentVersionId();
        assertNotNull(currentVersion, "Bootstrap should have loaded a current version");

        Double latencyP99 = evaluator.evaluate(currentVersion);
        assertNotNull(latencyP99, "P99 latency should be evaluated for active version");
        assertTrue(latencyP99 > 0.0, "P99 latency must be positive");
    }

    @Test
    void testUnloadedVersionReturnsNull() {
        Double result = evaluator.evaluate("unloaded_xyz_99");
        assertNull(result, "Unloaded version must return null");
    }
}
