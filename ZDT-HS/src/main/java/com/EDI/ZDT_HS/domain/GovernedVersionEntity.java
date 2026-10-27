package com.EDI.ZDT_HS.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "governed_versions")
public class GovernedVersionEntity {
    @Id
    @Column(name = "version_id", length = 64)
    private String versionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "governance_status", nullable = false, length = 32)
    private GovernanceStatus status;

    @Column(length = 64)
    private String sha256;

    @Column(length = 512)
    private String sourcePath;

    @Column(length = 128)
    private String inputShape;

    @Column(length = 128)
    private String outputShape;

    @Column(length = 128)
    private String registeredBy;

    private Instant registeredAt;

    @Column(length = 512)
    private String changeReason;

    @Column(length = 32)
    private String validationStatus;

    @Column(columnDefinition = "CLOB")
    private String validationReport;

    @Column(length = 128)
    private String approvedBy;

    private Instant approvedAt;

    @Column(length = 512)
    private String approvalComment;

    @Column(length = 128)
    private String rejectedBy;

    @Column(length = 512)
    private String rejectionReason;

    public String getVersionId() { return versionId; }
    public void setVersionId(String v) { versionId = v; }
    public GovernanceStatus getStatus() { return status; }
    public void setStatus(GovernanceStatus s) { status = s; }
    public String getSha256() { return sha256; }
    public void setSha256(String v) { sha256 = v; }
    public String getSourcePath() { return sourcePath; }
    public void setSourcePath(String v) { sourcePath = v; }
    public String getInputShape() { return inputShape; }
    public void setInputShape(String v) { inputShape = v; }
    public String getOutputShape() { return outputShape; }
    public void setOutputShape(String v) { outputShape = v; }
    public String getRegisteredBy() { return registeredBy; }
    public void setRegisteredBy(String v) { registeredBy = v; }
    public Instant getRegisteredAt() { return registeredAt; }
    public void setRegisteredAt(Instant v) { registeredAt = v; }
    public String getChangeReason() { return changeReason; }
    public void setChangeReason(String v) { changeReason = v; }
    public String getValidationStatus() { return validationStatus; }
    public void setValidationStatus(String v) { validationStatus = v; }
    public String getValidationReport() { return validationReport; }
    public void setValidationReport(String v) { validationReport = v; }
    public String getApprovedBy() { return approvedBy; }
    public void setApprovedBy(String v) { approvedBy = v; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant v) { approvedAt = v; }
    public String getApprovalComment() { return approvalComment; }
    public void setApprovalComment(String v) { approvalComment = v; }
    public String getRejectedBy() { return rejectedBy; }
    public void setRejectedBy(String v) { rejectedBy = v; }
    public String getRejectionReason() { return rejectionReason; }
    public void setRejectionReason(String v) { rejectionReason = v; }
}
