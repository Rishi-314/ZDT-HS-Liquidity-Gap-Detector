package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.config.AssessmentGateProperties;
import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.repository.AssessmentRepository;
import com.EDI.ZDT_HS.assessment.repository.FrameworkProfileRepository;
import com.EDI.ZDT_HS.assessment.repository.MetricResultRepository;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.governance.SwapDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.stream.Collectors;

@Component
public class AssessmentGate {

    private final AssessmentRepository assessmentRepo;
    private final MetricResultRepository metricResultRepo;
    private final FrameworkProfileRepository profileRepo;
    private final AuditWriter auditWriter;
    private final AssessmentGateProperties gateProperties;
    private final TransactionTemplate txTemplate;

    public AssessmentGate(AssessmentRepository assessmentRepo,
                          MetricResultRepository metricResultRepo,
                          FrameworkProfileRepository profileRepo,
                          AuditWriter auditWriter,
                          AssessmentGateProperties gateProperties,
                          PlatformTransactionManager txManager) {
        this.assessmentRepo = assessmentRepo;
        this.metricResultRepo = metricResultRepo;
        this.profileRepo = profileRepo;
        this.auditWriter = auditWriter;
        this.gateProperties = gateProperties;
        this.txTemplate = new TransactionTemplate(txManager);
        this.txTemplate.setReadOnly(true);
    }

    public void assertCanSwap(String versionId) {
        // a. If !gate.enabled -> return immediately. Zero cost.
        if (gateProperties == null || gateProperties.getGate() == null || !gateProperties.getGate().isEnabled()) {
            return;
        }

        // b. Query latest assessment
        Optional<AssessmentEntity> latestOpt = assessmentRepo.findTopByVersionIdOrderByStartedAtDesc(versionId);
        if (latestOpt.isEmpty()) {
            auditWriter.append("ASSESSMENT_GATE_DENIED", versionId, "system",
                    Map.of("reason", "no assessment exists"));
            throw new SwapDeniedException(versionId,
                    "no assessment exists for version " + versionId +
                            "; run POST /governance/assessments before swap");
        }

        AssessmentEntity assessment = latestOpt.get();
        String id = assessment.getId();
        MetricStatus overallStatus = assessment.getOverallStatus();

        // c. If assessment.getOverallStatus().equals("FAIL")
        if (overallStatus == MetricStatus.FAIL || "FAIL".equalsIgnoreCase(overallStatus != null ? overallStatus.name() : "")) {
            auditWriter.append("ASSESSMENT_GATE_DENIED", versionId, "system",
                    Map.of("reason", "assessment failed", "assessmentId", id));
            throw new SwapDeniedException(versionId,
                    "assessment " + id + " FAILED; see /governance/assessments/" + id + "/report");
        }

        // d. If assessment.getOverallStatus().equals("WARNING") AND gate.warningBlocks == true
        if ((overallStatus == MetricStatus.WARNING || "WARNING".equalsIgnoreCase(overallStatus != null ? overallStatus.name() : ""))
                && gateProperties.getGate().isWarningBlocks()) {
            auditWriter.append("ASSESSMENT_GATE_DENIED", versionId, "system",
                    Map.of("reason", "assessment warning", "assessmentId", id));
            throw new SwapDeniedException(versionId,
                    "assessment " + id + " WARNING; see /governance/assessments/" + id + "/report");
        }

        // e. Query metric results for this assessment. Find any with:
        //    provenance == NOT_ASSESSED AND severity == CRITICAL
        List<MetricResultEntity> results = metricResultRepo.findByAssessmentId(id);
        Map<String, MetricResultEntity> resultsByMetricId = results.stream()
                .collect(Collectors.toMap(MetricResultEntity::getMetricId, r -> r, (r1, r2) -> r1));

        // Read critical metric definitions inside isolated read-only transaction
        Map<String, String> criticalMetrics = txTemplate.execute(status -> {
            Map<String, String> map = new LinkedHashMap<>();
            FrameworkProfileEntity profile = profileRepo.findByCategoryAndActiveTrue(assessment.getCategory()).orElse(null);
            if (profile != null && profile.getCheckpoints() != null) {
                for (CheckpointDefinitionEntity cp : profile.getCheckpoints()) {
                    if (cp.getMetrics() != null) {
                        for (MetricDefinitionEntity m : cp.getMetrics()) {
                            if (m.getSeverity() == MetricSeverity.CRITICAL) {
                                map.put(m.getMetricId(), m.getName() != null ? m.getName() : m.getMetricId());
                            }
                        }
                    }
                }
            }
            return map;
        });

        if (criticalMetrics != null) {
            for (Map.Entry<String, String> entry : criticalMetrics.entrySet()) {
                String metricId = entry.getKey();
                String metricName = entry.getValue();
                MetricResultEntity r = resultsByMetricId.get(metricId);
                if (r == null || r.getProvenance() == EvidenceProvenance.NOT_ASSESSED || r.getStatus() == MetricStatus.NOT_ASSESSED) {
                    auditWriter.append("ASSESSMENT_GATE_DENIED", versionId, "system",
                            Map.of("reason", "critical metric missing", "metricId", metricId));
                    throw new SwapDeniedException(versionId,
                            "critical metric missing: " + metricName +
                                    "; submit evidence via POST /governance/assessments/" + id + "/evidence");
                }
            }
        }

        // f. Otherwise -> APPROVED
        double score = assessment.getComplianceScore() != null ? assessment.getComplianceScore() : 0.0;
        double completeness = assessment.getCompletenessPct() != null ? assessment.getCompletenessPct() : 0.0;
        auditWriter.append("ASSESSMENT_GATE_APPROVED", versionId, "system",
                Map.of("assessmentId", id, "score", score, "completeness", completeness));
    }
}
