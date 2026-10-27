package com.EDI.ZDT_HS.governance;

public class VersionNotFoundException extends RuntimeException {
    private final String versionId;

    public VersionNotFoundException(String versionId) {
        super("Version not found: " + versionId);
        this.versionId = versionId;
    }

    public String getVersionId() {
        return versionId;
    }
}
