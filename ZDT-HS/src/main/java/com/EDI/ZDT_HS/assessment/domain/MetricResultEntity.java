package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "gov_metric_result", indexes = {
    @Index(name = "idx_metric_res_asm_met", columnList = "assessment_id, metric_id")
})
public class MetricResultEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assessment_id", nullable = false)
    private AssessmentEntity assessment;

    @Column(name = "metric_id", nullable = false, length = 64)
    private String metricId;

    @Column(name = "metric_name", nullable = false, length = 128)
    private String metricName;

    @Enumerated(EnumType.STRING)
    @Column(name = "checkpoint_type", nullable = false, length = 32)
    private CheckpointType checkpointType;

    @Column(name = "value_double")
    private Double valueDouble;

    @Column(name = "value_string", length = 256)
    private String valueString;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private MetricStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "provenance", nullable = false, length = 32)
    private EvidenceProvenance provenance;

    @Column(name = "recorded_by", length = 128)
    private String recordedBy;

    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    @Column(name = "evidence_ref", length = 512)
    private String evidenceRef;

    public MetricResultEntity() {}

    public MetricResultEntity(AssessmentEntity assessment, String metricId, String metricName,
                              CheckpointType checkpointType, Double valueDouble, String valueString,
                              MetricStatus status, EvidenceProvenance provenance, String recordedBy,
                              Instant recordedAt, String evidenceRef) {
        this.assessment = assessment;
        this.metricId = metricId;
        this.metricName = metricName;
        this.checkpointType = checkpointType;
        this.valueDouble = valueDouble;
        this.valueString = valueString;
        this.status = status;
        this.provenance = provenance;
        this.recordedBy = recordedBy;
        this.recordedAt = recordedAt;
        this.evidenceRef = evidenceRef;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public AssessmentEntity getAssessment() { return assessment; }
    public void setAssessment(AssessmentEntity assessment) { this.assessment = assessment; }

    public String getMetricId() { return metricId; }
    public void setMetricId(String metricId) { this.metricId = metricId; }

    public String getMetricName() { return metricName; }
    public void setMetricName(String metricName) { this.metricName = metricName; }

    public CheckpointType getCheckpointType() { return checkpointType; }
    public void setCheckpointType(CheckpointType checkpointType) { this.checkpointType = checkpointType; }

    public Double getValueDouble() { return valueDouble; }
    public void setValueDouble(Double valueDouble) { this.valueDouble = valueDouble; }

    public String getValueString() { return valueString; }
    public void setValueString(String valueString) { this.valueString = valueString; }

    public MetricStatus getStatus() { return status; }
    public void setStatus(MetricStatus status) { this.status = status; }

    public EvidenceProvenance getProvenance() { return provenance; }
    public void setProvenance(EvidenceProvenance provenance) { this.provenance = provenance; }

    public String getRecordedBy() { return recordedBy; }
    public void setRecordedBy(String recordedBy) { this.recordedBy = recordedBy; }

    public Instant getRecordedAt() { return recordedAt; }
    public void setRecordedAt(Instant recordedAt) { this.recordedAt = recordedAt; }

    public String getEvidenceRef() { return evidenceRef; }
    public void setEvidenceRef(String evidenceRef) { this.evidenceRef = evidenceRef; }
}
