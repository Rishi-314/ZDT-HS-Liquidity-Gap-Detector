package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "gov_checkpoint_result")
public class CheckpointResultEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assessment_id", nullable = false)
    private AssessmentEntity assessment;

    @Enumerated(EnumType.STRING)
    @Column(name = "checkpoint_type", nullable = false, length = 32)
    private CheckpointType checkpointType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private MetricStatus status;

    @Column(name = "weighted_score", nullable = false)
    private double weightedScore;

    public CheckpointResultEntity() {}

    public CheckpointResultEntity(AssessmentEntity assessment, CheckpointType checkpointType,
                                  MetricStatus status, double weightedScore) {
        this.assessment = assessment;
        this.checkpointType = checkpointType;
        this.status = status;
        this.weightedScore = weightedScore;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public AssessmentEntity getAssessment() { return assessment; }
    public void setAssessment(AssessmentEntity assessment) { this.assessment = assessment; }

    public CheckpointType getCheckpointType() { return checkpointType; }
    public void setCheckpointType(CheckpointType checkpointType) { this.checkpointType = checkpointType; }

    public MetricStatus getStatus() { return status; }
    public void setStatus(MetricStatus status) { this.status = status; }

    public double getWeightedScore() { return weightedScore; }
    public void setWeightedScore(double weightedScore) { this.weightedScore = weightedScore; }
}
