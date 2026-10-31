package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelLoadsEvaluatorTests {

    private NaiveVersionManager versionManager;
    private ModelLoadsEvaluator evaluator;

    @BeforeEach
    void setup() {
        versionManager = mock(NaiveVersionManager.class);
        evaluator = new ModelLoadsEvaluator(versionManager);
    }

    @Test
    void testLoadedActiveVersionReturnsOne() {
        ModelVersion mv = mock(ModelVersion.class);
        when(mv.getVersionId()).thenReturn("v1");
        when(mv.getSession()).thenReturn(mock(ai.onnxruntime.OrtSession.class));
        when(mv.getState()).thenReturn(ModelVersion.State.ACTIVE);

        when(versionManager.getLoadedVersions()).thenReturn(List.of(mv));

        Double result = evaluator.evaluate("v1");
        assertEquals(1.0, result);
    }

    @Test
    void testVersionNotInLoadedVersionsReturnsZero() {
        when(versionManager.getLoadedVersions()).thenReturn(List.of());
        Double result = evaluator.evaluate("v-missing");
        assertEquals(0.0, result);
    }
}
