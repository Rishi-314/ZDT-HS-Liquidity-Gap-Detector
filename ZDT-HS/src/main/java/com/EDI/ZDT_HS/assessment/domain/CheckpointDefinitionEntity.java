package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "gov_checkpoint_definition")
public class CheckpointDefinitionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "profile_id", nullable = false)
    private FrameworkProfileEntity profile;

    @Enumerated(EnumType.STRING)
    @Column(name = "checkpoint_type", nullable = false, length = 32)
    private CheckpointType checkpointType;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "ordinal", nullable = false)
    private int ordinal;

    @Column(name = "required", nullable = false)
    private boolean required;

    @OneToMany(mappedBy = "checkpointDefinition", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<MetricDefinitionEntity> metrics = new ArrayList<>();

    public CheckpointDefinitionEntity() {}

    public CheckpointDefinitionEntity(FrameworkProfileEntity profile, CheckpointType checkpointType,
                                      String displayName, int ordinal, boolean required) {
        this.profile = profile;
        this.checkpointType = checkpointType;
        this.displayName = displayName;
        this.ordinal = ordinal;
        this.required = required;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public FrameworkProfileEntity getProfile() { return profile; }
    public void setProfile(FrameworkProfileEntity profile) { this.profile = profile; }

    public CheckpointType getCheckpointType() { return checkpointType; }
    public void setCheckpointType(CheckpointType checkpointType) { this.checkpointType = checkpointType; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public int getOrdinal() { return ordinal; }
    public void setOrdinal(int ordinal) { this.ordinal = ordinal; }

    public boolean isRequired() { return required; }
    public void setRequired(boolean required) { this.required = required; }

    public List<MetricDefinitionEntity> getMetrics() { return metrics; }
    public void setMetrics(List<MetricDefinitionEntity> metrics) { this.metrics = metrics; }
}
