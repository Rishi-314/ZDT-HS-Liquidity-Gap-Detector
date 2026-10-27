package com.EDI.ZDT_HS.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "audit_events",
       indexes = @Index(name = "idx_audit_seq",
                        columnList = "seq", unique = true))
public class AuditEventEntity {
    @Id
    @Column(name = "seq")
    private long seq;

    @Column(name = "event_timestamp", nullable = false)
    private Instant timestamp;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "version_id", length = 64)
    private String versionId;

    @Column(length = 128)
    private String actor;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    @Column(columnDefinition = "CLOB")
    private String payload;

    @Column(name = "prev_hash", nullable = false, length = 64)
    private String prevHash;

    @Column(nullable = false, length = 64)
    private String hash;

    public long getSeq() { return seq; }
    public void setSeq(long v) { seq = v; }
    public Instant getTimestamp() { return timestamp; }
    public void setTimestamp(Instant v) { timestamp = v; }
    public String getEventType() { return eventType; }
    public void setEventType(String v) { eventType = v; }
    public String getVersionId() { return versionId; }
    public void setVersionId(String v) { versionId = v; }
    public String getActor() { return actor; }
    public void setActor(String v) { actor = v; }
    public String getCorrelationId() { return correlationId; }
    public void setCorrelationId(String v) { correlationId = v; }
    public String getPayload() { return payload; }
    public void setPayload(String v) { payload = v; }
    public String getPrevHash() { return prevHash; }
    public void setPrevHash(String v) { prevHash = v; }
    public String getHash() { return hash; }
    public void setHash(String v) { hash = v; }
}
