package com.EDI.ZDT_HS.liquidity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "liquidity_change_events", indexes = {
        @Index(name = "idx_liq_chg_ts", columnList = "detected_at"),
        @Index(name = "idx_liq_chg_cat", columnList = "category")
})
public class ModelChangeEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "detected_at", nullable = false)
    private Instant detectedAt;

    @Column(name = "category", nullable = false, length = 40)
    private String category;

    @Column(name = "severity", nullable = false, length = 16)
    private String severity;

    @Column(name = "model_id", length = 64)
    private String modelId;

    @Column(name = "previous_value", length = 128)
    private String previousValue;

    @Column(name = "current_value", length = 128)
    private String currentValue;

    @Column(name = "summary", nullable = false, length = 512)
    private String summary;

    @Column(name = "acknowledged", nullable = false)
    private boolean acknowledged = false;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    public ModelChangeEventEntity() {}

    public Long getId() { return id; }
    public Instant getDetectedAt() { return detectedAt; }
    public void setDetectedAt(Instant detectedAt) { this.detectedAt = detectedAt; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getModelId() { return modelId; }
    public void setModelId(String modelId) { this.modelId = modelId; }
    public String getPreviousValue() { return previousValue; }
    public void setPreviousValue(String previousValue) { this.previousValue = previousValue; }
    public String getCurrentValue() { return currentValue; }
    public void setCurrentValue(String currentValue) { this.currentValue = currentValue; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public boolean isAcknowledged() { return acknowledged; }
    public void setAcknowledged(boolean acknowledged) { this.acknowledged = acknowledged; }
    public String getCorrelationId() { return correlationId; }
    public void setCorrelationId(String correlationId) { this.correlationId = correlationId; }
}
