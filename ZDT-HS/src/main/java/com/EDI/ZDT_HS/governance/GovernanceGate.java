package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.domain.GovernanceStatus;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class GovernanceGate {

    public record GateResult(boolean passed, String status, String reason, Map<String, Object> details) {}

    private final GovernedVersionRepository versions;
    private final AuditWriter audit;

    public GovernanceGate(
            GovernedVersionRepository versions, AuditWriter audit) {
        this.versions = versions;
        this.audit = audit;
    }

    public GateResult evaluate(String versionId) {
        GovernedVersionEntity record = versions.findById(versionId).orElse(null);
        if (record == null) {
            return new GateResult(true, "UNREGISTERED_LEGACY",
                    "Not in governed_versions (legacy pass-through)",
                    Map.of("governed", false));
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("governed", true);
        details.put("governanceStatus", record.getStatus().name());
        details.put("registeredBy", record.getRegisteredBy());
        details.put("approvedBy", record.getApprovedBy());
        details.put("twoPersonVerified", record.getRegisteredBy() != null && record.getApprovedBy() != null
                && !record.getRegisteredBy().trim().equalsIgnoreCase(record.getApprovedBy().trim()));

        if (record.getStatus() != GovernanceStatus.APPROVED) {
            String reason = "Governance status is " + record.getStatus() + "; expected APPROVED";
            return new GateResult(false, "DENIED", reason, details);
        }

        // Enforce two-person approval for non-bootstrap governed versions
        if (!"system:bootstrap".equalsIgnoreCase(record.getRegisteredBy())
                && record.getRegisteredBy() != null
                && record.getApprovedBy() != null
                && record.getRegisteredBy().trim().equalsIgnoreCase(record.getApprovedBy().trim())) {
            String reason = "Two-person approval violation: registrant and approver are identical (" + record.getApprovedBy() + ")";
            return new GateResult(false, "DENIED", reason, details);
        }

        return new GateResult(true, "APPROVED", "Two-person governance approval satisfied", details);
    }

    public void assertCanSwap(String versionId) {
        var record = versions.findById(versionId).orElse(null);

        // Preserve compatibility for unregistered legacy versions.
        if (record == null) return;

        GateResult res = evaluate(versionId);
        if (!res.passed()) {
            audit.append("SWAP_DENIED", versionId, "system",
                    Map.of("reason", res.reason()));
            throw new SwapDeniedException(versionId, res.reason());
        }

        audit.append("SWAP_REQUESTED", versionId, "system",
                Map.of("status", "APPROVED"));
    }
}
