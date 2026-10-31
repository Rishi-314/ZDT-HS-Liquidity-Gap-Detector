package com.EDI.ZDT_HS.assessment.service;

import com.EDI.ZDT_HS.assessment.domain.*;
import com.EDI.ZDT_HS.assessment.repository.*;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.governance.VersionNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AssessmentService {

    private final AssessmentRepository assessmentRepo;
    private final FrameworkProfileRepository profileRepo;
    private final MetricResultRepository metricResultRepo;
    private final CheckpointResultRepository checkpointResultRepo;
    private final RecommendationRuleRepository recommendationRepo;
    private final MetricStatusResolver statusResolver;
    private final AuditWriter auditWriter;
    private final ObjectMapper mapper;

    public AssessmentService(AssessmentRepository assessmentRepo,
                             FrameworkProfileRepository profileRepo,
                             MetricResultRepository metricResultRepo,
                             CheckpointResultRepository checkpointResultRepo,
                             RecommendationRuleRepository recommendationRepo,
                             MetricStatusResolver statusResolver,
                             AuditWriter auditWriter,
                             ObjectMapper mapper) {
        this.assessmentRepo = assessmentRepo;
        this.profileRepo = profileRepo;
        this.metricResultRepo = metricResultRepo;
        this.checkpointResultRepo = checkpointResultRepo;
        this.recommendationRepo = recommendationRepo;
        this.statusResolver = statusResolver;
        this.auditWriter = auditWriter;
        this.mapper = mapper;
    }

    @Transactional
    public AssessmentEntity start(String versionId, ModelCategory category, String useCaseOverlay, String actor) {
        FrameworkProfileEntity profile = profileRepo.findByCategoryAndActiveTrue(category)
                .orElseThrow(() -> new IllegalArgumentException("No active framework profile for category: " + category));

        String assessmentId = UUID.randomUUID().toString();
        String startedBy = (actor != null && !actor.isBlank()) ? actor : "anonymous";

        // Snapshot thresholds as JSON
        List<Map<String, Object>> snapshotList = new ArrayList<>();
        for (CheckpointDefinitionEntity cp : profile.getCheckpoints()) {
            for (MetricDefinitionEntity m : cp.getMetrics()) {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("metricId", m.getMetricId());
                map.put("name", m.getName());
                map.put("checkpoint", cp.getCheckpointType().name());
                map.put("direction", m.getDirection().name());
                map.put("warnBound", m.getWarnBound());
                map.put("failBound", m.getFailBound());
                map.put("weight", m.getWeight());
                map.put("severity", m.getSeverity().name());
                map.put("required", m.isRequired());
                map.put("evidenceMode", m.getEvidenceMode().name());
                snapshotList.add(map);
            }
        }

        String snapshotJson;
        try {
            snapshotJson = mapper.writeValueAsString(snapshotList);
        } catch (Exception e) {
            snapshotJson = "[]";
        }

        AssessmentEntity assessment = new AssessmentEntity(
                assessmentId,
                versionId,
                category,
                useCaseOverlay,
                profile.getVersion(),
                snapshotJson,
                Instant.now(),
                startedBy
        );

        AssessmentEntity saved = assessmentRepo.save(assessment);

        // Audit ASSESSMENT_STARTED
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("assessmentId", saved.getId());
        auditPayload.put("category", category.name());
        auditPayload.put("frameworkVersion", profile.getVersion());
        if (useCaseOverlay != null) {
            auditPayload.put("useCaseOverlay", useCaseOverlay);
        }

        auditWriter.append("ASSESSMENT_STARTED", versionId, startedBy, auditPayload);

        return saved;
    }

    @Transactional
    public MetricResultEntity submitEvidence(String assessmentId, String metricId,
                                            Double value, String valueString,
                                            String actor, String evidenceRef) {
        AssessmentEntity assessment = assessmentRepo.findById(assessmentId)
                .orElseThrow(() -> new VersionNotFoundException("Assessment not found: " + assessmentId));

        FrameworkProfileEntity profile = profileRepo.findByCategoryAndActiveTrue(assessment.getCategory())
                .orElseThrow(() -> new IllegalStateException("Active profile not found for " + assessment.getCategory()));

        MetricDefinitionEntity metricDef = profile.getCheckpoints().stream()
                .flatMap(cp -> cp.getMetrics().stream())
                .filter(m -> m.getMetricId().equals(metricId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown metric: " + metricId + " for category: " + assessment.getCategory()));

        MetricStatus status = statusResolver.resolve(metricDef, value);
        String recordedBy = (actor != null && !actor.isBlank()) ? actor : "anonymous";

        MetricResultEntity result = metricResultRepo.findByAssessmentIdAndMetricId(assessmentId, metricId)
                .orElseGet(() -> new MetricResultEntity(
                        assessment,
                        metricId,
                        metricDef.getName(),
                        metricDef.getCheckpointDefinition().getCheckpointType(),
                        value,
                        valueString != null ? valueString : (value != null ? String.valueOf(value) : null),
                        status,
                        EvidenceProvenance.SUBMITTED,
                        recordedBy,
                        Instant.now(),
                        evidenceRef
                ));

        result.setValueDouble(value);
        result.setValueString(valueString != null ? valueString : (value != null ? String.valueOf(value) : null));
        result.setStatus(status);
        result.setProvenance(EvidenceProvenance.SUBMITTED);
        result.setRecordedBy(recordedBy);
        result.setRecordedAt(Instant.now());
        result.setEvidenceRef(evidenceRef);

        MetricResultEntity saved = metricResultRepo.save(result);

        // Audit EVIDENCE_SUBMITTED
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("assessmentId", assessmentId);
        auditPayload.put("metricId", metricId);
        auditPayload.put("status", status.name());
        auditPayload.put("provenance", EvidenceProvenance.SUBMITTED.name());
        if (value != null) auditPayload.put("valueDouble", value);
        if (valueString != null) auditPayload.put("valueString", valueString);
        if (evidenceRef != null) auditPayload.put("evidenceRef", evidenceRef);

        auditWriter.append("EVIDENCE_SUBMITTED", assessment.getVersionId(), recordedBy, auditPayload);

        return saved;
    }

    @Transactional(readOnly = true)
    public AssessmentReportDto getReport(String assessmentId) {
        AssessmentEntity assessment = assessmentRepo.findById(assessmentId)
                .orElseThrow(() -> new VersionNotFoundException("Assessment not found: " + assessmentId));

        FrameworkProfileEntity profile = profileRepo.findByCategoryAndActiveTrue(assessment.getCategory())
                .orElseThrow(() -> new IllegalStateException("Active profile not found for " + assessment.getCategory()));

        List<CheckpointResultEntity> cpResults = checkpointResultRepo.findByAssessmentId(assessmentId);
        Map<CheckpointType, CheckpointResultEntity> cpResultsMap = cpResults.stream()
                .collect(Collectors.toMap(CheckpointResultEntity::getCheckpointType, r -> r, (a, b) -> a));

        List<MetricResultEntity> metricResults = metricResultRepo.findByAssessmentId(assessmentId);
        Map<String, MetricResultEntity> metricResultsMap = metricResults.stream()
                .collect(Collectors.toMap(MetricResultEntity::getMetricId, r -> r, (a, b) -> a));

        List<CheckpointReportDto> checkpointReports = new ArrayList<>();
        for (CheckpointDefinitionEntity cpDef : profile.getCheckpoints()) {
            CheckpointResultEntity cpRes = cpResultsMap.get(cpDef.getCheckpointType());
            MetricStatus cpStatus = cpRes != null ? cpRes.getStatus() : MetricStatus.NOT_ASSESSED;
            double cpScore = cpRes != null ? cpRes.getWeightedScore() : 0.0;

            List<MetricReportDto> metricReports = new ArrayList<>();
            for (MetricDefinitionEntity mDef : cpDef.getMetrics()) {
                MetricResultEntity mRes = metricResultsMap.get(mDef.getMetricId());
                MetricStatus mStatus = mRes != null ? mRes.getStatus() : MetricStatus.NOT_ASSESSED;
                EvidenceProvenance mProv = mRes != null ? mRes.getProvenance() : EvidenceProvenance.NOT_ASSESSED;
                Double valDouble = mRes != null ? mRes.getValueDouble() : null;
                String valStr = mRes != null ? mRes.getValueString() : null;
                String recBy = mRes != null ? mRes.getRecordedBy() : null;
                Instant recAt = mRes != null ? mRes.getRecordedAt() : null;
                String evRef = mRes != null ? mRes.getEvidenceRef() : null;

                String recommendation = null;
                if (mStatus == MetricStatus.FAIL || mStatus == MetricStatus.WARNING) {
                    recommendation = recommendationRepo.findByMetricIdAndStatus(mDef.getMetricId(), mStatus)
                            .map(RecommendationRuleEntity::getRecommendationText)
                            .orElse(mDef.getRecommendationText());
                }

                metricReports.add(new MetricReportDto(
                        mDef.getMetricId(),
                        mDef.getName(),
                        cpDef.getCheckpointType().name(),
                        mDef.getDirection().name(),
                        mDef.getWarnBound(),
                        mDef.getFailBound(),
                        mDef.getWeight(),
                        mDef.getSeverity().name(),
                        mDef.isRequired(),
                        mDef.getEvidenceMode().name(),
                        valDouble,
                        valStr,
                        mStatus.name(),
                        mProv.name(),
                        recBy,
                        recAt,
                        evRef,
                        recommendation
                ));
            }

            checkpointReports.add(new CheckpointReportDto(
                    cpDef.getCheckpointType().name(),
                    cpDef.getDisplayName(),
                    cpDef.getOrdinal(),
                    cpDef.isRequired(),
                    cpStatus.name(),
                    cpScore,
                    metricReports
            ));
        }

        return new AssessmentReportDto(
                assessment.getId(),
                assessment.getVersionId(),
                assessment.getCategory().name(),
                assessment.getUseCaseOverlay(),
                assessment.getFrameworkVersion(),
                assessment.getStartedAt(),
                assessment.getCompletedAt(),
                assessment.getComplianceScore(),
                assessment.getCompletenessPct(),
                assessment.getRiskClass() != null ? assessment.getRiskClass().name() : null,
                assessment.getOverallStatus() != null ? assessment.getOverallStatus().name() : null,
                assessment.getStartedBy(),
                checkpointReports,
                "Actor identity is self-asserted; no authentication is enforced.",
                "Risk class is an internal rating from configured rules, not regulatory."
        );
    }

    @Transactional(readOnly = true)
    public List<AssessmentSummaryDto> getHistoryForVersion(String versionId) {
        return assessmentRepo.findByVersionIdOrderByStartedAtDesc(versionId).stream()
                .map(a -> new AssessmentSummaryDto(
                        a.getId(),
                        a.getVersionId(),
                        a.getCategory().name(),
                        a.getUseCaseOverlay(),
                        a.getFrameworkVersion(),
                        a.getStartedAt(),
                        a.getCompletedAt(),
                        a.getComplianceScore(),
                        a.getCompletenessPct(),
                        a.getRiskClass() != null ? a.getRiskClass().name() : null,
                        a.getOverallStatus() != null ? a.getOverallStatus().name() : null,
                        a.getStartedBy()
                ))
                .collect(Collectors.toList());
    }

    // DTO records
    public record AssessmentReportDto(
            String id,
            String versionId,
            String category,
            String useCaseOverlay,
            int frameworkVersion,
            Instant startedAt,
            Instant completedAt,
            Double complianceScore,
            Double completenessPct,
            String riskClass,
            String overallStatus,
            String startedBy,
            List<CheckpointReportDto> checkpoints,
            String actorDisclaimer,
            String riskDisclaimer
    ) {}

    public record CheckpointReportDto(
            String checkpointType,
            String displayName,
            int ordinal,
            boolean required,
            String status,
            double weightedScore,
            List<MetricReportDto> metrics
    ) {}

    public record MetricReportDto(
            String metricId,
            String name,
            String checkpointType,
            String direction,
            Double warnBound,
            Double failBound,
            double weight,
            String severity,
            boolean required,
            String evidenceMode,
            Double valueDouble,
            String valueString,
            String status,
            String provenance,
            String recordedBy,
            Instant recordedAt,
            String evidenceRef,
            String recommendation
    ) {}

    public record AssessmentSummaryDto(
            String id,
            String versionId,
            String category,
            String useCaseOverlay,
            int frameworkVersion,
            Instant startedAt,
            Instant completedAt,
            Double complianceScore,
            Double completenessPct,
            String riskClass,
            String overallStatus,
            String startedBy
    ) {}
}
