package com.EDI.ZDT_HS.governance;

public class SwapDeniedException extends RuntimeException {
    private final String versionId;
    private final String reason;

    public SwapDeniedException(String versionId, String reason) {
        super("Swap denied for " + versionId + ": " + reason);
        this.versionId = versionId;
        this.reason = reason;
    }

    public String getVersionId() { return versionId; }
    public String getReason() { return reason; }
}
