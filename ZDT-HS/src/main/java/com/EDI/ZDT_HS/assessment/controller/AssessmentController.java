package com.EDI.ZDT_HS.assessment.controller;

import com.EDI.ZDT_HS.assessment.domain.AssessmentEntity;
import com.EDI.ZDT_HS.assessment.domain.MetricResultEntity;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.assessment.repository.AssessmentRepository;
import com.EDI.ZDT_HS.assessment.service.AssessmentEngine;
import com.EDI.ZDT_HS.assessment.service.AssessmentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/governance/assessments")
public class AssessmentController {

    private final AssessmentService assessmentService;
    private final AssessmentEngine assessmentEngine;
    private final AssessmentRepository assessmentRepo;

    public AssessmentController(AssessmentService assessmentService,
                                AssessmentEngine assessmentEngine,
                                AssessmentRepository assessmentRepo) {
        this.assessmentService = assessmentService;
        this.assessmentEngine = assessmentEngine;
        this.assessmentRepo = assessmentRepo;
    }

    @GetMapping
    public List<AssessmentEntity> listAll() {
        List<AssessmentEntity> list = assessmentRepo.findAllByOrderByStartedAtDesc();
        for (AssessmentEntity a : list) {
            a.setCheckpointResults(null);
            a.setMetricResults(null);
        }
        return list;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> startAssessment(@RequestBody StartAssessmentRequest request) {
        if (request.versionId() == null || request.versionId().isBlank()) {
            throw new IllegalArgumentException("versionId must not be blank");
        }
        if (request.category() == null) {
            throw new IllegalArgumentException("category must not be null");
        }

        AssessmentEntity assessment = assessmentService.start(
                request.versionId(),
                request.category(),
                request.useCaseOverlay(),
                request.actor()
        );

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("assessmentId", assessment.getId());
        resp.put("versionId", assessment.getVersionId());
        resp.put("category", assessment.getCategory().name());
        resp.put("useCaseOverlay", assessment.getUseCaseOverlay());
        resp.put("frameworkVersion", assessment.getFrameworkVersion());
        resp.put("startedAt", assessment.getStartedAt());
        resp.put("startedBy", assessment.getStartedBy());
        resp.put("overallStatus", assessment.getOverallStatus() != null ? assessment.getOverallStatus().name() : null);

        return ResponseEntity.status(HttpStatus.CREATED).body(resp);
    }

    @PostMapping("/{id}/evidence")
    public ResponseEntity<Map<String, Object>> submitEvidence(@PathVariable("id") String id,
                                                              @RequestBody SubmitEvidenceRequest request) {
        if (request.metricId() == null || request.metricId().isBlank()) {
            throw new IllegalArgumentException("metricId must not be blank");
        }

        MetricResultEntity result = assessmentService.submitEvidence(
                id,
                request.metricId(),
                request.value(),
                request.valueString(),
                request.actor(),
                request.evidenceRef()
        );

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("assessmentId", id);
        resp.put("metricId", result.getMetricId());
        resp.put("name", result.getMetricName());
        resp.put("checkpointType", result.getCheckpointType().name());
        resp.put("status", result.getStatus().name());
        resp.put("provenance", result.getProvenance().name());
        resp.put("valueDouble", result.getValueDouble());
        resp.put("valueString", result.getValueString());
        resp.put("recordedBy", result.getRecordedBy());
        resp.put("recordedAt", result.getRecordedAt());
        resp.put("evidenceRef", result.getEvidenceRef());

        return ResponseEntity.ok(resp);
    }

    @PostMapping("/{id}/evaluate")
    public ResponseEntity<Map<String, Object>> evaluate(@PathVariable("id") String id) {
        AssessmentEntity evaluated = assessmentEngine.evaluate(id);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("assessmentId", evaluated.getId());
        resp.put("versionId", evaluated.getVersionId());
        resp.put("category", evaluated.getCategory().name());
        resp.put("frameworkVersion", evaluated.getFrameworkVersion());
        resp.put("complianceScore", evaluated.getComplianceScore());
        resp.put("completenessPct", evaluated.getCompletenessPct());
        resp.put("riskClass", evaluated.getRiskClass() != null ? evaluated.getRiskClass().name() : null);
        resp.put("overallStatus", evaluated.getOverallStatus() != null ? evaluated.getOverallStatus().name() : null);
        resp.put("completedAt", evaluated.getCompletedAt());

        return ResponseEntity.ok(resp);
    }

    @GetMapping("/{id}/report")
    public ResponseEntity<AssessmentService.AssessmentReportDto> getReport(@PathVariable("id") String id) {
        AssessmentService.AssessmentReportDto report = assessmentService.getReport(id);
        return ResponseEntity.ok(report);
    }

    @GetMapping("/version/{versionId}")
    public ResponseEntity<List<AssessmentService.AssessmentSummaryDto>> getHistoryForVersion(@PathVariable("versionId") String versionId) {
        List<AssessmentService.AssessmentSummaryDto> history = assessmentService.getHistoryForVersion(versionId);
        return ResponseEntity.ok(history);
    }

    public record StartAssessmentRequest(
            String versionId,
            ModelCategory category,
            String useCaseOverlay,
            String actor
    ) {}

    public record SubmitEvidenceRequest(
            String metricId,
            Double value,
            String valueString,
            String actor,
            String evidenceRef
    ) {}
}
