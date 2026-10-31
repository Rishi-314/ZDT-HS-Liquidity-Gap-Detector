package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.evaluator.MetricEvaluator;
import com.EDI.ZDT_HS.assessment.repository.*;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.governance.VersionNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Component
public class AssessmentEngine {

    private static final Logger log = LoggerFactory.getLogger(AssessmentEngine.class);

    private final AssessmentRepository assessmentRepo;
    private final FrameworkProfileRepository profileRepo;
    private final MetricResultRepository metricResultRepo;
    private final CheckpointResultRepository checkpointResultRepo;
    private final MetricStatusResolver statusResolver;
    private final CheckpointEvaluator checkpointEvaluator;
    private final ComplianceScorer complianceScorer;
    private final RiskClassifier riskClassifier;
    private final AuditWriter auditWriter;
    private final Map<String, MetricEvaluator> evaluators = new HashMap<>();

    public AssessmentEngine(AssessmentRepository assessmentRepo,
                            FrameworkProfileRepository profileRepo,
                            MetricResultRepository metricResultRepo,
                            CheckpointResultRepository checkpointResultRepo,
                            MetricStatusResolver statusResolver,
                            CheckpointEvaluator checkpointEvaluator,
                            ComplianceScorer complianceScorer,
                            RiskClassifier riskClassifier,
                            AuditWriter auditWriter,
                            List<MetricEvaluator> evaluatorBeans) {
        this.assessmentRepo = assessmentRepo;
        this.profileRepo = profileRepo;
        this.metricResultRepo = metricResultRepo;
        this.checkpointResultRepo = checkpointResultRepo;
        this.statusResolver = statusResolver;
        this.checkpointEvaluator = checkpointEvaluator;
        this.complianceScorer = complianceScorer;
        this.riskClassifier = riskClassifier;
        this.auditWriter = auditWriter;

        if (evaluatorBeans != null) {
            for (MetricEvaluator ev : evaluatorBeans) {
                evaluators.put(ev.metricId(), ev);
            }
        }
    }

    @Transactional
    public AssessmentEntity evaluate(String assessmentId) {
        AssessmentEntity assessment = assessmentRepo.findById(assessmentId)
                .orElseThrow(() -> new VersionNotFoundException("Assessment not found: " + assessmentId));

        FrameworkProfileEntity profile = profileRepo.findByCategoryAndActiveTrue(assessment.getCategory())
                .orElseThrow(() -> new IllegalStateException("Active profile not found for " + assessment.getCategory()));

        // Collect all metric definitions from profile
        List<MetricDefinitionEntity> allMetrics = new ArrayList<>();
        for (CheckpointDefinitionEntity cp : profile.getCheckpoints()) {
            allMetrics.addAll(cp.getMetrics());
        }

        // Existing results
        List<MetricResultEntity> existingResults = metricResultRepo.findByAssessmentId(assessmentId);
        Map<String, MetricResultEntity> resultsMap = new HashMap<>();
        for (MetricResultEntity res : existingResults) {
            resultsMap.put(res.getMetricId(), res);
        }

        // Run COMPUTED evaluators where submitter hasn't already provided evidence
        for (MetricDefinitionEntity def : allMetrics) {
            MetricResultEntity existing = resultsMap.get(def.getMetricId());
            boolean submitterWon = existing != null && existing.getProvenance() == EvidenceProvenance.SUBMITTED;

            if (def.getEvidenceMode() == EvidenceProvenance.COMPUTED && !submitterWon) {
                MetricEvaluator evaluator = evaluators.get(def.getMetricId());
                Double value = null;
                if (evaluator != null) {
                    try {
                        value = evaluator.evaluate(assessment.getVersionId());
                    } catch (Exception e) {
                        log.warn("Evaluator {} failed for version {}: {}",
                                def.getMetricId(), assessment.getVersionId(), e.getMessage());
                    }
                }

                MetricStatus status = statusResolver.resolve(def, value);
                EvidenceProvenance provenance = value != null ? EvidenceProvenance.COMPUTED : EvidenceProvenance.NOT_ASSESSED;

                if (existing == null) {
                    existing = new MetricResultEntity(
                            assessment,
                            def.getMetricId(),
                            def.getName(),
                            def.getCheckpointDefinition().getCheckpointType(),
                            value,
                            value != null ? String.valueOf(value) : null,
                            status,
                            provenance,
                            "platform:evaluator",
                            Instant.now(),
                            null
                    );
                } else {
                    existing.setValueDouble(value);
                    existing.setValueString(value != null ? String.valueOf(value) : null);
                    existing.setStatus(status);
                    existing.setProvenance(provenance);
                    existing.setRecordedAt(Instant.now());
                }
                metricResultRepo.save(existing);
                resultsMap.put(def.getMetricId(), existing);
            } else if (existing == null) {
                // Metric has no evidence yet
                MetricResultEntity notAssessed = new MetricResultEntity(
                        assessment,
                        def.getMetricId(),
                        def.getName(),
                        def.getCheckpointDefinition().getCheckpointType(),
                        null,
                        null,
                        MetricStatus.NOT_ASSESSED,
                        EvidenceProvenance.NOT_ASSESSED,
                        "system",
                        Instant.now(),
                        null
                );
                metricResultRepo.save(notAssessed);
                resultsMap.put(def.getMetricId(), notAssessed);
            } else {
                // Ensure status is up to date based on definition thresholds
                existing.setStatus(statusResolver.resolve(def, existing.getValueDouble()));
                metricResultRepo.save(existing);
            }
        }

        // Evaluate checkpoints and persist results
        List<CheckpointResultEntity> existingCpResults = checkpointResultRepo.findByAssessmentId(assessmentId);
        checkpointResultRepo.deleteAll(existingCpResults);

        MetricStatus worstCheckpointStatus = MetricStatus.PASS;
        for (CheckpointDefinitionEntity cp : profile.getCheckpoints()) {
            MetricStatus cpStatus = checkpointEvaluator.evaluate(cp.getMetrics(), resultsMap);
            ComplianceScorer.ScoreResult cpScore = complianceScorer.calculate(cp.getMetrics(), resultsMap);

            CheckpointResultEntity cpResult = new CheckpointResultEntity(
                    assessment,
                    cp.getCheckpointType(),
                    cpStatus,
                    cpScore.complianceScore()
            );
            checkpointResultRepo.save(cpResult);

            if (cpStatus == MetricStatus.FAIL) {
                worstCheckpointStatus = MetricStatus.FAIL;
            } else if (cpStatus == MetricStatus.WARNING && worstCheckpointStatus != MetricStatus.FAIL) {
                worstCheckpointStatus = MetricStatus.WARNING;
            }
        }

        // Compute overall score, completeness, and risk class
        ComplianceScorer.ScoreResult overallScore = complianceScorer.calculate(allMetrics, resultsMap);
        RiskClass risk = riskClassifier.classify(
                overallScore.complianceScore(),
                overallScore.completenessPct(),
                allMetrics,
                resultsMap
        );

        assessment.setComplianceScore(overallScore.complianceScore());
        assessment.setCompletenessPct(overallScore.completenessPct());
        assessment.setRiskClass(risk);
        assessment.setOverallStatus(worstCheckpointStatus);
        assessment.setCompletedAt(Instant.now());

        AssessmentEntity updated = assessmentRepo.save(assessment);

        // Audit via existing AuditWriter
        Map<String, Object> auditPayload = new HashMap<>();
        auditPayload.put("assessmentId", updated.getId());
        auditPayload.put("category", updated.getCategory().name());
        auditPayload.put("score", updated.getComplianceScore());
        auditPayload.put("completeness", updated.getCompletenessPct());
        auditPayload.put("riskClass", updated.getRiskClass().name());
        auditPayload.put("overallStatus", updated.getOverallStatus().name());

        auditWriter.append("ASSESSMENT_EVALUATED", updated.getVersionId(), updated.getStartedBy(), auditPayload);

        return updated;
    }
}
