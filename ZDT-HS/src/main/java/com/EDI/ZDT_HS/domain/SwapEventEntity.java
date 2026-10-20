package com.EDI.ZDT_HS.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "swap_events", indexes = {
    @Index(name = "idx_swapped_at", columnList = "swapped_at")
})
public class SwapEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "from_version", length = 64)
    private String fromVersion;

    @Column(name = "to_version", nullable = false, length = 64)
    private String toVersion;

    @Column(name = "swapped_at", nullable = false)
    private Instant swappedAt;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    public SwapEventEntity() {}

    public SwapEventEntity(String fromVersion, String toVersion,
                           Instant swappedAt, String correlationId) {
        this.fromVersion = fromVersion;
        this.toVersion = toVersion;
        this.swappedAt = swappedAt;
        this.correlationId = correlationId;
    }

    public Long getId() { return id; }
    public String getFromVersion() { return fromVersion; }
    public String getToVersion() { return toVersion; }
    public Instant getSwappedAt() { return swappedAt; }
    public String getCorrelationId() { return correlationId; }
}
