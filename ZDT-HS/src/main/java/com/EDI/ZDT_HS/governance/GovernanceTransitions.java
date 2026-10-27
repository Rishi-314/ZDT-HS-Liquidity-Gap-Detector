package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.domain.GovernanceStatus;
import java.util.Map;
import java.util.Set;

public final class GovernanceTransitions {
    private static final Map<GovernanceStatus, Set<GovernanceStatus>> TABLE =
        Map.of(
            GovernanceStatus.REGISTERED,
                Set.of(GovernanceStatus.VALIDATED,
                       GovernanceStatus.VALIDATION_FAILED),
            GovernanceStatus.VALIDATED,
                Set.of(GovernanceStatus.APPROVED,
                       GovernanceStatus.REJECTED),
            GovernanceStatus.VALIDATION_FAILED,
                Set.of(GovernanceStatus.REGISTERED,
                       GovernanceStatus.REJECTED),
            GovernanceStatus.APPROVED,
                Set.of(GovernanceStatus.RETIRED),
            GovernanceStatus.REJECTED, Set.of(),
            GovernanceStatus.RETIRED, Set.of()
        );

    public static boolean isLegal(
            GovernanceStatus from, GovernanceStatus to) {
        return TABLE.getOrDefault(from, Set.of()).contains(to);
    }

    private GovernanceTransitions() {}
}
