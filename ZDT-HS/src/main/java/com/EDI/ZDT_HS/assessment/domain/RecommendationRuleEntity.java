package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "gov_recommendation_rule", indexes = {
    @Index(name = "idx_rec_metric_status", columnList = "metric_id, status")
})
public class RecommendationRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "metric_id", nullable = false, length = 64)
    private String metricId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private MetricStatus status;

    @Column(name = "recommendation_text", nullable = false, length = 512)
    private String recommendationText;

    public RecommendationRuleEntity() {}

    public RecommendationRuleEntity(String metricId, MetricStatus status, String recommendationText) {
        this.metricId = metricId;
        this.status = status;
        this.recommendationText = recommendationText;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getMetricId() { return metricId; }
    public void setMetricId(String metricId) { this.metricId = metricId; }

    public MetricStatus getStatus() { return status; }
    public void setStatus(MetricStatus status) { this.status = status; }

    public String getRecommendationText() { return recommendationText; }
    public void setRecommendationText(String recommendationText) { this.recommendationText = recommendationText; }
}
