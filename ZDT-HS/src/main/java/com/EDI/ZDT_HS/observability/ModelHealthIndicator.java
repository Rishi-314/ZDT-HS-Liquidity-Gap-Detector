package com.EDI.ZDT_HS.observability;

import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component("model")
public class ModelHealthIndicator implements HealthIndicator {

    private final NaiveVersionManager manager;

    public ModelHealthIndicator(NaiveVersionManager manager) {
        this.manager = manager;
    }

    @Override
    public Health health() {
        String current = manager.getCurrentVersionId();
        if (current == null) {
            return Health.down()
                    .withDetail("reason", "no active model version")
                    .build();
        }

        ModelVersion currentVersion = null;
        Map<String, String> states = new HashMap<>();
        int activeCount = 0;
        int quarantinedCount = 0;

        for (ModelVersion v : manager.getLoadedVersions()) {
            states.put(v.getVersionId(), v.getState().name());
            switch (v.getState()) {
                case ACTIVE, DRAINING, TERMINATING -> activeCount++;
                case QUARANTINED -> quarantinedCount++;
                default -> {}
            }
        }

        for (ModelVersion v : manager.getLoadedVersions()) {
            if (v.getVersionId().equals(current)) {
                currentVersion = v;
                break;
            }
        }

        if (currentVersion == null) {
            return Health.down()
                    .withDetail("current", current)
                    .withDetail("reason", "current version not in registry")
                    .build();
        }

        Health.Builder b = Health.up()
                .withDetail("current", current)
                .withDetail("current_state", currentVersion.getState().name())
                .withDetail("current_active_requests", currentVersion.getActiveRequestCount())
                .withDetail("loaded_versions", states.size())
                .withDetail("versions", states);

        if (quarantinedCount > 0) {
            b = b.withDetail("quarantined_versions", quarantinedCount);
        }

        return b.build();
    }
}