package com.EDI.ZDT_HS;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.governance.GovernanceService;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;

@SpringBootApplication
public class ZdtHsApplication {

    private static final Logger log = LoggerFactory.getLogger(ZdtHsApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(ZdtHsApplication.class, args);
    }

    @Bean
    CommandLineRunner init(NaiveVersionManager versionManager, ZdtConfig config, GovernanceService governanceService) {
        return args -> {
            for (var entry : config.getModels().entrySet()) {
                String id = entry.getKey();
                String path = entry.getValue().getPath();
                try {
                    versionManager.loadVersion(id, path);
                } catch (Exception e) {
                    log.error("Failed to load {} from {}: {}", id, path, e.getMessage());
                }
            }
            governanceService.bootstrapLoadedVersions();
            if (!config.getModels().isEmpty()) {
                String first = config.getModels().keySet().iterator().next();
                if (versionManager.getCurrentVersionId() == null) {
                    versionManager.activateInitial(first);
                    log.info("Startup — activated version {}", first);
                } else {
                    log.info("Startup — active version already initialized to {} (self-healing/prior activation); skipping {}",
                            versionManager.getCurrentVersionId(), first);
                }
            }
        };
    }
}
