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

    public record GateResult(
            boolean passed,
            String status,
            String reason,
            String auditEventType,
            Map<String, Object> auditPayload,
            Map<String, Object> details
    ) {}

    public GateResult evaluate(String versionId) {
        if (gateProperties == null || gateProperties.getGate() == null || !gateProperties.getGate().isEnabled()) {
            return new GateResult(true, "DISABLED", "Assessment gate disabled", null, Map.of(), Map.of("enabled", false));
        }

        Optional<AssessmentEntity> latestOpt = assessmentRepo.findTopByVersionIdOrderByStartedAtDesc(versionId);
        if (latestOpt.isEmpty()) {
            return new GateResult(
                    false, "DENIED",
                    "no assessment exists for version " + versionId + "; run POST /governance/assessments before swap",
                    "ASSESSMENT_GATE_DENIED",
                    Map.of("reason", "no assessment exists"),
                    Map.of("enabled", true, "hasAssessment", false)
            );
        }

        AssessmentEntity assessment = latestOpt.get();
        String id = assessment.getId();
        MetricStatus overallStatus = assessment.getOverallStatus();
        double score = assessment.getComplianceScore() != null ? assessment.getComplianceScore() : 0.0;
        double completeness = assessment.getCompletenessPct() != null ? assessment.getCompletenessPct() : 0.0;
        double minScore = gateProperties.getGate().getMinComplianceScore();

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("enabled", true);
        details.put("hasAssessment", true);
        details.put("assessmentId", id);
        details.put("category", assessment.getCategory().name());
        details.put("overallStatus", overallStatus != null ? overallStatus.name() : "NOT_ASSESSED");
        details.put("complianceScore", score);
        details.put("minComplianceScore", minScore);
        details.put("completenessPct", completeness);
        details.put("riskClass", assessment.getRiskClass() != null ? assessment.getRiskClass().name() : null);

        if (overallStatus == MetricStatus.FAIL || "FAIL".equalsIgnoreCase(overallStatus != null ? overallStatus.name() : "")) {
            return new GateResult(
                    false, "DENIED",
                    "assessment " + id + " FAILED; see /governance/assessments/" + id + "/report",
                    "ASSESSMENT_GATE_DENIED",
                    Map.of("reason", "assessment failed", "assessmentId", id),
                    details
            );
        }

        if ((overallStatus == MetricStatus.WARNING || "WARNING".equalsIgnoreCase(overallStatus != null ? overallStatus.name() : ""))
                && gateProperties.getGate().isWarningBlocks()) {
            return new GateResult(
                    false, "DENIED",
                    "assessment " + id + " WARNING; see /governance/assessments/" + id + "/report",
                    "ASSESSMENT_GATE_DENIED",
                    Map.of("reason", "assessment warning", "assessmentId", id),
                    details
            );
        }

        if (assessment.getComplianceScore() == null || score < minScore) {
            return new GateResult(
                    false, "DENIED",
                    String.format(Locale.US, "quality score %.1f%% is below minimum threshold %.1f%% for assessment %s", score, minScore, id),
                    "ASSESSMENT_GATE_DENIED",
                    Map.of("reason", "quality score below threshold", "assessmentId", id, "score", score, "minScore", minScore),
                    details
            );
        }

        List<MetricResultEntity> results = metricResultRepo.findByAssessmentId(id);
        Map<String, MetricResultEntity> resultsByMetricId = results.stream()
                .collect(Collectors.toMap(MetricResultEntity::getMetricId, r -> r, (r1, r2) -> r1));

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
                    return new GateResult(
                            false, "DENIED",
                            "critical metric missing: " + metricName + "; submit evidence via POST /governance/assessments/" + id + "/evidence",
                            "ASSESSMENT_GATE_DENIED",
                            Map.of("reason", "critical metric missing", "metricId", metricId),
                            details
                    );
                }
            }
        }

        return new GateResult(
                true, "APPROVED",
                String.format(Locale.US, "Quality threshold satisfied (score=%.1f%% >= %.1f%%)", score, minScore),
                "ASSESSMENT_GATE_APPROVED",
                Map.of("assessmentId", id, "score", score, "completeness", completeness),
                details
        );
    }

    public void assertCanSwap(String versionId) {
        GateResult res = evaluate(versionId);
        if (res.auditEventType() != null) {
            auditWriter.append(res.auditEventType(), versionId, "system", res.auditPayload());
        }
        if (!res.passed()) {
            throw new SwapDeniedException(versionId, res.reason());
        }
    }
}
