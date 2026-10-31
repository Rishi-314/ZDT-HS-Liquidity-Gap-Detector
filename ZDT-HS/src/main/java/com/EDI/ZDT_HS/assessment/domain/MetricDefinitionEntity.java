package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "gov_metric_definition", indexes = {
    @Index(name = "idx_metric_def_id", columnList = "metric_id")
})
public class MetricDefinitionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "checkpoint_definition_id", nullable = false)
    private CheckpointDefinitionEntity checkpointDefinition;

    @Column(name = "metric_id", nullable = false, length = 64)
    private String metricId;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 32)
    private MetricDirection direction;

    @Column(name = "warn_bound")
    private Double warnBound;

    @Column(name = "fail_bound")
    private Double failBound;

    @Column(name = "weight", nullable = false)
    private double weight;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 32)
    private MetricSeverity severity;

    @Column(name = "required", nullable = false)
    private boolean required;

    @Enumerated(EnumType.STRING)
    @Column(name = "evidence_mode", nullable = false, length = 32)
    private EvidenceProvenance evidenceMode;

    @Column(name = "recommendation_text", length = 512)
    private String recommendationText;

    public MetricDefinitionEntity() {}

    public MetricDefinitionEntity(CheckpointDefinitionEntity checkpointDefinition, String metricId,
                                  String name, MetricDirection direction, Double warnBound, Double failBound,
                                  double weight, MetricSeverity severity, boolean required,
                                  EvidenceProvenance evidenceMode, String recommendationText) {
        this.checkpointDefinition = checkpointDefinition;
        this.metricId = metricId;
        this.name = name;
        this.direction = direction;
        this.warnBound = warnBound;
        this.failBound = failBound;
        this.weight = weight;
        this.severity = severity;
        this.required = required;
        this.evidenceMode = evidenceMode;
        this.recommendationText = recommendationText;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public CheckpointDefinitionEntity getCheckpointDefinition() { return checkpointDefinition; }
    public void setCheckpointDefinition(CheckpointDefinitionEntity checkpointDefinition) { this.checkpointDefinition = checkpointDefinition; }

    public String getMetricId() { return metricId; }
    public void setMetricId(String metricId) { this.metricId = metricId; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public MetricDirection getDirection() { return direction; }
    public void setDirection(MetricDirection direction) { this.direction = direction; }

    public Double getWarnBound() { return warnBound; }
    public void setWarnBound(Double warnBound) { this.warnBound = warnBound; }

    public Double getFailBound() { return failBound; }
    public void setFailBound(Double failBound) { this.failBound = failBound; }

    public double getWeight() { return weight; }
    public void setWeight(double weight) { this.weight = weight; }

    public MetricSeverity getSeverity() { return severity; }
    public void setSeverity(MetricSeverity severity) { this.severity = severity; }

    public boolean isRequired() { return required; }
    public void setRequired(boolean required) { this.required = required; }

    public EvidenceProvenance getEvidenceMode() { return evidenceMode; }
    public void setEvidenceMode(EvidenceProvenance evidenceMode) { this.evidenceMode = evidenceMode; }

    public String getRecommendationText() { return recommendationText; }
    public void setRecommendationText(String recommendationText) { this.recommendationText = recommendationText; }
}
