package com.EDI.ZDT_HS.assessment.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "gov_framework_profile", indexes = {
    @Index(name = "idx_profile_cat_act", columnList = "category, active")
})
public class FrameworkProfileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ModelCategory category;

    @Column(name = "use_case_overlay", length = 64)
    private String useCaseOverlay;

    @Column(nullable = false)
    private int version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private boolean active;

    @OneToMany(mappedBy = "profile", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("ordinal ASC")
    private List<CheckpointDefinitionEntity> checkpoints = new ArrayList<>();

    public FrameworkProfileEntity() {}

    public FrameworkProfileEntity(ModelCategory category, String useCaseOverlay, int version, Instant createdAt, boolean active) {
        this.category = category;
        this.useCaseOverlay = useCaseOverlay;
        this.version = version;
        this.createdAt = createdAt;
        this.active = active;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public ModelCategory getCategory() { return category; }
    public void setCategory(ModelCategory category) { this.category = category; }

    public String getUseCaseOverlay() { return useCaseOverlay; }
    public void setUseCaseOverlay(String useCaseOverlay) { this.useCaseOverlay = useCaseOverlay; }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }

    public List<CheckpointDefinitionEntity> getCheckpoints() { return checkpoints; }
    public void setCheckpoints(List<CheckpointDefinitionEntity> checkpoints) { this.checkpoints = checkpoints; }
}
