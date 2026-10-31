package com.EDI.ZDT_HS.assessment.evaluator;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ShapeCheckEvaluatorTests {

    private GovernedVersionRepository repo;
    private NaiveVersionManager versionManager;
    private ShapeCheckEvaluator evaluator;

    @BeforeEach
    void setup() {
        repo = mock(GovernedVersionRepository.class);
        versionManager = mock(NaiveVersionManager.class);
        evaluator = new ShapeCheckEvaluator(repo, versionManager);
    }

    @Test
    void testRegisteredVersionWithMatchingShapeReturnsOne() throws Exception {
        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId("v1");
        entity.setInputShape("Input3: [1, 1, 28, 28]");
        when(repo.findById("v1")).thenReturn(Optional.of(entity));

        ModelVersion mv = mock(ModelVersion.class);
        when(mv.getVersionId()).thenReturn("v1");
        OrtSession session = mock(OrtSession.class);
        when(mv.getSession()).thenReturn(session);

        NodeInfo nodeInfo = mock(NodeInfo.class);
        TensorInfo tensorInfo = mock(TensorInfo.class);
        when(tensorInfo.getShape()).thenReturn(new long[]{1, 1, 28, 28});
        when(nodeInfo.getInfo()).thenReturn(tensorInfo);

        Map<String, NodeInfo> inputInfo = Collections.singletonMap("Input3", nodeInfo);
        when(session.getInputInfo()).thenReturn(inputInfo);

        when(versionManager.getLoadedVersions()).thenReturn(List.of(mv));

        Double result = evaluator.evaluate("v1");
        assertEquals(1.0, result);
    }

    @Test
    void testRegisteredVersionWithMismatchedShapeReturnsZero() throws Exception {
        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId("v1");
        entity.setInputShape("Input3: [1, 3, 224, 224]");
        when(repo.findById("v1")).thenReturn(Optional.of(entity));

        ModelVersion mv = mock(ModelVersion.class);
        when(mv.getVersionId()).thenReturn("v1");
        OrtSession session = mock(OrtSession.class);
        when(mv.getSession()).thenReturn(session);

        NodeInfo nodeInfo = mock(NodeInfo.class);
        TensorInfo tensorInfo = mock(TensorInfo.class);
        when(tensorInfo.getShape()).thenReturn(new long[]{1, 1, 28, 28});
        when(nodeInfo.getInfo()).thenReturn(tensorInfo);

        Map<String, NodeInfo> inputInfo = Collections.singletonMap("Input3", nodeInfo);
        when(session.getInputInfo()).thenReturn(inputInfo);

        when(versionManager.getLoadedVersions()).thenReturn(List.of(mv));

        Double result = evaluator.evaluate("v1");
        assertEquals(0.0, result);
    }

    @Test
    void testUnregisteredVersionReturnsNull() {
        when(repo.findById("v-missing")).thenReturn(Optional.empty());
        Double result = evaluator.evaluate("v-missing");
        assertNull(result);
    }
}
