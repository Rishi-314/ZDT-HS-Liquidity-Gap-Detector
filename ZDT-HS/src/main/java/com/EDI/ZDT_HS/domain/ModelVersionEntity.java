package com.EDI.ZDT_HS.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "model_versions", indexes = {
    @Index(name = "idx_version_id", columnList = "version_id"),
    @Index(name = "idx_loaded_at", columnList = "loaded_at")
})
public class ModelVersionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "version_id", nullable = false, length = 64)
    private String versionId;

    @Column(name = "instance_id", nullable = false, length = 64)
    private String instanceId;

    @Column(name = "model_path", nullable = false, length = 512)
    private String modelPath;

    @Column(name = "loaded_at", nullable = false)
    private Instant loadedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "final_state", length = 32)
    private String finalState;

    public ModelVersionEntity() {}

    public ModelVersionEntity(String versionId, String instanceId,
                              String modelPath, Instant loadedAt) {
        this.versionId = versionId;
        this.instanceId = instanceId;
        this.modelPath = modelPath;
        this.loadedAt = loadedAt;
    }

    public Long getId() { return id; }
    public String getVersionId() { return versionId; }
    public String getInstanceId() { return instanceId; }
    public String getModelPath() { return modelPath; }
    public Instant getLoadedAt() { return loadedAt; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }
    public String getFinalState() { return finalState; }
    public void setFinalState(String finalState) { this.finalState = finalState; }
}
