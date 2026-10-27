package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.domain.GovernanceStatus;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.springframework.stereotype.Component;
import java.util.Map;

@Component
public class GovernanceGate {
    private final GovernedVersionRepository versions;
    private final AuditWriter audit;

    public GovernanceGate(
            GovernedVersionRepository versions, AuditWriter audit) {
        this.versions = versions;
        this.audit = audit;
    }

    public void assertCanSwap(String versionId) {
        var record = versions.findById(versionId).orElse(null);

        // Preserve compatibility for unregistered legacy versions.
        if (record == null) return;

        if (record.getStatus() != GovernanceStatus.APPROVED) {
            String reason = "Governance status is " + record.getStatus()
                + "; expected APPROVED";
            audit.append("SWAP_DENIED", versionId, "system",
                Map.of("reason", reason));
            throw new SwapDeniedException(versionId, reason);
        }

        audit.append("SWAP_REQUESTED", versionId, "system",
            Map.of("status", "APPROVED"));
    }
}
