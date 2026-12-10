package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.config.AssessmentGateProperties;
import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.repository.AssessmentRepository;
import com.EDI.ZDT_HS.assessment.repository.MetricResultRepository;
import com.EDI.ZDT_HS.domain.AuditEventEntity;
import com.EDI.ZDT_HS.governance.SwapDeniedException;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class AssessmentGateTests {

    @Autowired
    private AssessmentGate assessmentGate;

    @Autowired
    private AssessmentGateProperties gateProperties;

    @Autowired
    private AssessmentRepository assessmentRepo;

    @Autowired
    private MetricResultRepository metricResultRepo;

    @Autowired
    private AuditEventRepository auditRepo;

    @AfterEach
    void resetGateProperties() {
        gateProperties.getGate().setEnabled(false);
        gateProperties.getGate().setWarningBlocks(false);
    }

    private AssessmentEntity createAssessment(String versionId, MetricStatus status) {
        String id = UUID.randomUUID().toString();
        AssessmentEntity assessment = new AssessmentEntity(
                id, versionId, ModelCategory.TRADITIONAL_ML, null, 1, "[]", Instant.now(), "tester"
        );
        assessment.setOverallStatus(status);
        assessment.setComplianceScore(
                status == MetricStatus.PASS ? 100.0 : (status == MetricStatus.WARNING ? 80.0 : 50.0));
        assessment.setCompletenessPct(100.0);
        return assessmentRepo.save(assessment);
    }

    private void seedAllMetrics(AssessmentEntity assessment, MetricStatus criticalStatus, EvidenceProvenance criticalProv) {
        // TRADITIONAL_ML critical metrics: file_integrity, model_loads, accuracy
        metricResultRepo.save(new MetricResultEntity(
                assessment, "file_integrity", "File Integrity", CheckpointType.VALIDATION,
                1.0, "1.0", MetricStatus.PASS, EvidenceProvenance.COMPUTED, "auto", Instant.now(), null
        ));
        metricResultRepo.save(new MetricResultEntity(
                assessment, "model_loads", "Model Loads", CheckpointType.VALIDATION,
                1.0, "1.0", MetricStatus.PASS, EvidenceProvenance.COMPUTED, "auto", Instant.now(), null
        ));
        metricResultRepo.save(new MetricResultEntity(
                assessment, "accuracy", "Validation Accuracy", CheckpointType.VALIDATION,
                0.95, "0.95", criticalStatus, criticalProv, "manual", Instant.now(), null
        ));
        metricResultRepo.save(new MetricResultEntity(
                assessment, "latency_p99_ms", "Latency P99", CheckpointType.VALIDATION,
                20.0, "20.0", MetricStatus.PASS, EvidenceProvenance.COMPUTED, "auto", Instant.now(), null
        ));
        metricResultRepo.save(new MetricResultEntity(
                assessment, "input_shape_match", "Input Shape Match", CheckpointType.VALIDATION,
                1.0, "1.0", MetricStatus.PASS, EvidenceProvenance.COMPUTED, "auto", Instant.now(), null
        ));
        metricResultRepo.save(new MetricResultEntity(
                assessment, "f1_score", "F1 Score", CheckpointType.VALIDATION,
                0.90, "0.90", MetricStatus.PASS, EvidenceProvenance.SUBMITTED, "manual", Instant.now(), null
        ));
        metricResultRepo.save(new MetricResultEntity(
                assessment, "fairness_gap", "Fairness Gap", CheckpointType.FAIRNESS_EXPLAINABILITY,
                0.02, "0.02", MetricStatus.PASS, EvidenceProvenance.SUBMITTED, "manual", Instant.now(), null
        ));
    }

    @Nested
    @DisplayName("Gate Disabled")
    class GateDisabled {

        @BeforeEach
        void setup() {
            gateProperties.getGate().setEnabled(false);
            gateProperties.getGate().setWarningBlocks(false);
        }

        @Test
        void testGateDisabledNoAssessmentAllows() {
            assertDoesNotThrow(() -> assessmentGate.assertCanSwap("unassessed-model-disabled"));
        }

        @Test
        void testGateDisabledFailedAssessmentAllows() {
            String versionId = "failed-model-disabled";
            AssessmentEntity failed = createAssessment(versionId, MetricStatus.FAIL);
            seedAllMetrics(failed, MetricStatus.FAIL, EvidenceProvenance.SUBMITTED);
            assertDoesNotThrow(() -> assessmentGate.assertCanSwap(versionId));
        }
    }

    @Nested
    @DisplayName("Gate Enabled")
    class GateEnabled {

        @BeforeEach
        void setup() {
            gateProperties.getGate().setEnabled(true);
            gateProperties.getGate().setWarningBlocks(false);
        }

        @Test
        void testNoAssessmentDenied() {
            SwapDeniedException ex = assertThrows(SwapDeniedException.class, () ->
                    assessmentGate.assertCanSwap("v3-nonexistent-asm")
            );
            assertTrue(ex.getReason().contains("no assessment"), "Reason should indicate no assessment exists");
        }

        @Test
        void testFailedAssessmentDenied() {
            String versionId = "test-fail-v1";
            AssessmentEntity asm = createAssessment(versionId, MetricStatus.FAIL);
            seedAllMetrics(asm, MetricStatus.FAIL, EvidenceProvenance.SUBMITTED);
            SwapDeniedException ex = assertThrows(SwapDeniedException.class, () ->
                    assessmentGate.assertCanSwap(versionId)
            );
            assertTrue(ex.getReason().contains("assessment"), "Reason should indicate assessment failure");
        }

        @Test
        void testWarningAssessmentAllowed() {
            String versionId = "test-warn-allowed-v1";
            AssessmentEntity asm = createAssessment(versionId, MetricStatus.WARNING);
            seedAllMetrics(asm, MetricStatus.PASS, EvidenceProvenance.SUBMITTED);
            assertDoesNotThrow(() -> assessmentGate.assertCanSwap(versionId));
        }

        @Test
        void testWarningAssessmentDeniedWhenWarningBlocks() {
            gateProperties.getGate().setWarningBlocks(true);
            String versionId = "test-warn-denied-v1";
            AssessmentEntity asm = createAssessment(versionId, MetricStatus.WARNING);
            seedAllMetrics(asm, MetricStatus.PASS, EvidenceProvenance.SUBMITTED);
            SwapDeniedException ex = assertThrows(SwapDeniedException.class, () ->
                    assessmentGate.assertCanSwap(versionId)
            );
            assertTrue(ex.getReason().contains("assessment"), "Reason should indicate assessment warning");
        }

        @Test
        void testPassedAssessmentAllowed() {
            String versionId = "test-pass-v1";
            AssessmentEntity asm = createAssessment(versionId, MetricStatus.PASS);
            seedAllMetrics(asm, MetricStatus.PASS, EvidenceProvenance.SUBMITTED);
            assertDoesNotThrow(() -> assessmentGate.assertCanSwap(versionId));
        }

        @Test
        void testLowQualityScoreDenied() {
            String versionId = "test-low-score-v1";
            AssessmentEntity asm = createAssessment(versionId, MetricStatus.WARNING);
            asm.setComplianceScore(55.0);
            assessmentRepo.save(asm);
            seedAllMetrics(asm, MetricStatus.PASS, EvidenceProvenance.SUBMITTED);
            SwapDeniedException ex = assertThrows(SwapDeniedException.class, () ->
                    assessmentGate.assertCanSwap(versionId)
            );
            assertTrue(ex.getReason().contains("quality score"), "Reason should indicate quality score below threshold");
        }

        @Test
        void testCriticalMetricMissingDenied() {
            String versionId = "test-crit-missing-v1";
            AssessmentEntity asm = createAssessment(versionId, MetricStatus.PASS);
            // accuracy is CRITICAL, mark as NOT_ASSESSED
            seedAllMetrics(asm, MetricStatus.NOT_ASSESSED, EvidenceProvenance.NOT_ASSESSED);
            SwapDeniedException ex = assertThrows(SwapDeniedException.class, () ->
                    assessmentGate.assertCanSwap(versionId)
            );
            assertTrue(ex.getReason().contains("critical metric"), "Reason should indicate critical metric missing");
        }

        @Test
        void testAuditEventWritten() {
            String versionId = "test-audit-denied-v1";
            assertThrows(SwapDeniedException.class, () ->
                    assessmentGate.assertCanSwap(versionId)
            );
            List<AuditEventEntity> events = auditRepo.findAllByOrderBySeqAsc();
            boolean found = events.stream()
                    .anyMatch(e -> "ASSESSMENT_GATE_DENIED".equals(e.getEventType()) && versionId.equals(e.getVersionId()));
            assertTrue(found, "ASSESSMENT_GATE_DENIED event should be recorded in audit_events");
        }
    }
}
