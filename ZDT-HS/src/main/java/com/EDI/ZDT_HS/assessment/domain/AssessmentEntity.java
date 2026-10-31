package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "gov_assessment", indexes = {
    @Index(name = "idx_asm_ver_started", columnList = "version_id, started_at")
})
public class AssessmentEntity {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "version_id", nullable = false, length = 64)
    private String versionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 32)
    private ModelCategory category;

    @Column(name = "use_case_overlay", length = 64)
    private String useCaseOverlay;

    @Column(name = "framework_version", nullable = false)
    private int frameworkVersion;

    @Column(name = "thresholds_snapshot", columnDefinition = "CLOB")
    private String thresholdsSnapshot;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "compliance_score")
    private Double complianceScore;

    @Column(name = "completeness_pct")
    private Double completenessPct;

    @Enumerated(EnumType.STRING)
    @Column(name = "risk_class", length = 32)
    private RiskClass riskClass;

    @Enumerated(EnumType.STRING)
    @Column(name = "overall_status", length = 32)
    private MetricStatus overallStatus;

    @Column(name = "started_by", length = 128)
    private String startedBy;

    @OneToMany(mappedBy = "assessment", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<CheckpointResultEntity> checkpointResults = new ArrayList<>();

    @OneToMany(mappedBy = "assessment", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<MetricResultEntity> metricResults = new ArrayList<>();

    public AssessmentEntity() {}

    public AssessmentEntity(String id, String versionId, ModelCategory category, String useCaseOverlay,
                            int frameworkVersion, String thresholdsSnapshot, Instant startedAt, String startedBy) {
        this.id = id;
        this.versionId = versionId;
        this.category = category;
        this.useCaseOverlay = useCaseOverlay;
        this.frameworkVersion = frameworkVersion;
        this.thresholdsSnapshot = thresholdsSnapshot;
        this.startedAt = startedAt;
        this.startedBy = startedBy;
        this.overallStatus = MetricStatus.NOT_ASSESSED;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getVersionId() { return versionId; }
    public void setVersionId(String versionId) { this.versionId = versionId; }

    public ModelCategory getCategory() { return category; }
    public void setCategory(ModelCategory category) { this.category = category; }

    public String getUseCaseOverlay() { return useCaseOverlay; }
    public void setUseCaseOverlay(String useCaseOverlay) { this.useCaseOverlay = useCaseOverlay; }

    public int getFrameworkVersion() { return frameworkVersion; }
    public void setFrameworkVersion(int frameworkVersion) { this.frameworkVersion = frameworkVersion; }

    public String getThresholdsSnapshot() { return thresholdsSnapshot; }
    public void setThresholdsSnapshot(String thresholdsSnapshot) { this.thresholdsSnapshot = thresholdsSnapshot; }

    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public Double getComplianceScore() { return complianceScore; }
    public void setComplianceScore(Double complianceScore) { this.complianceScore = complianceScore; }

    public Double getCompletenessPct() { return completenessPct; }
    public void setCompletenessPct(Double completenessPct) { this.completenessPct = completenessPct; }

    public RiskClass getRiskClass() { return riskClass; }
    public void setRiskClass(RiskClass riskClass) { this.riskClass = riskClass; }

    public MetricStatus getOverallStatus() { return overallStatus; }
    public void setOverallStatus(MetricStatus overallStatus) { this.overallStatus = overallStatus; }

    public String getStartedBy() { return startedBy; }
    public void setStartedBy(String startedBy) { this.startedBy = startedBy; }

    public List<CheckpointResultEntity> getCheckpointResults() { return checkpointResults; }
    public void setCheckpointResults(List<CheckpointResultEntity> checkpointResults) { this.checkpointResults = checkpointResults; }

    public List<MetricResultEntity> getMetricResults() { return metricResults; }
    public void setMetricResults(List<MetricResultEntity> metricResults) { this.metricResults = metricResults; }
}
