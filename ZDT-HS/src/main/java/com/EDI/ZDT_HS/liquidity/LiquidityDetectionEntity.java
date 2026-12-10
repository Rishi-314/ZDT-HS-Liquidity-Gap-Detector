package com.EDI.ZDT_HS.liquidity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "liquidity_detections", indexes = {
        @Index(name = "idx_liq_det_ts", columnList = "detected_at")
})
public class LiquidityDetectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "detected_at", nullable = false)
    private Instant detectedAt;

    @Column(name = "tick_timestamp", length = 64)
    private String tickTimestamp;

    @Column(name = "sample_index")
    private Integer sampleIndex;

    @Column(name = "best_bid")
    private double bestBid;

    @Column(name = "best_ask")
    private double bestAsk;

    @Column(name = "mid_price")
    private double midPrice;

    @Column(name = "spread")
    private double spread;

    @Column(name = "bid_depth")
    private double bidDepth;

    @Column(name = "spread_z")
    private double spreadZ;

    @Column(name = "depth_z")
    private double depthZ;

    @Column(name = "market_regime", length = 32)
    private String marketRegime;

    @Column(name = "model_used", length = 32)
    private String modelUsed;

    @Column(name = "version_id", length = 64)
    private String versionId;

    @Column(name = "decision", length = 16)
    private String decision;

    @Column(name = "confidence", length = 16)
    private String confidence;

    @Column(name = "ai_probability")
    private double aiProbability;

    @Column(name = "rule_triggered")
    private boolean ruleTriggered;

    @Column(name = "latency_ms")
    private double latencyMs;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    public LiquidityDetectionEntity() {}

    public Long getId() { return id; }
    public Instant getDetectedAt() { return detectedAt; }
    public void setDetectedAt(Instant detectedAt) { this.detectedAt = detectedAt; }
    public String getTickTimestamp() { return tickTimestamp; }
    public void setTickTimestamp(String tickTimestamp) { this.tickTimestamp = tickTimestamp; }
    public Integer getSampleIndex() { return sampleIndex; }
    public void setSampleIndex(Integer sampleIndex) { this.sampleIndex = sampleIndex; }
    public double getBestBid() { return bestBid; }
    public void setBestBid(double bestBid) { this.bestBid = bestBid; }
    public double getBestAsk() { return bestAsk; }
    public void setBestAsk(double bestAsk) { this.bestAsk = bestAsk; }
    public double getMidPrice() { return midPrice; }
    public void setMidPrice(double midPrice) { this.midPrice = midPrice; }
    public double getSpread() { return spread; }
    public void setSpread(double spread) { this.spread = spread; }
    public double getBidDepth() { return bidDepth; }
    public void setBidDepth(double bidDepth) { this.bidDepth = bidDepth; }
    public double getSpreadZ() { return spreadZ; }
    public void setSpreadZ(double spreadZ) { this.spreadZ = spreadZ; }
    public double getDepthZ() { return depthZ; }
    public void setDepthZ(double depthZ) { this.depthZ = depthZ; }
    public String getMarketRegime() { return marketRegime; }
    public void setMarketRegime(String marketRegime) { this.marketRegime = marketRegime; }
    public String getModelUsed() { return modelUsed; }
    public void setModelUsed(String modelUsed) { this.modelUsed = modelUsed; }
    public String getVersionId() { return versionId; }
    public void setVersionId(String versionId) { this.versionId = versionId; }
    public String getDecision() { return decision; }
    public void setDecision(String decision) { this.decision = decision; }
    public String getConfidence() { return confidence; }
    public void setConfidence(String confidence) { this.confidence = confidence; }
    public double getAiProbability() { return aiProbability; }
    public void setAiProbability(double aiProbability) { this.aiProbability = aiProbability; }
    public boolean isRuleTriggered() { return ruleTriggered; }
    public void setRuleTriggered(boolean ruleTriggered) { this.ruleTriggered = ruleTriggered; }
    public double getLatencyMs() { return latencyMs; }
    public void setLatencyMs(double latencyMs) { this.latencyMs = latencyMs; }
    public String getCorrelationId() { return correlationId; }
    public void setCorrelationId(String correlationId) { this.correlationId = correlationId; }
}
