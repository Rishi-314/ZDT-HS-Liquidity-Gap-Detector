package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.governance.GovernanceService;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

@Component
public class FileIntegrityEvaluator implements MetricEvaluator {

    private static final Logger log = LoggerFactory.getLogger(FileIntegrityEvaluator.class);

    private final GovernedVersionRepository governedVersionRepo;

    public FileIntegrityEvaluator(GovernedVersionRepository governedVersionRepo) {
        this.governedVersionRepo = governedVersionRepo;
    }

    @Override
    public String metricId() {
        return "file_integrity";
    }

    @Override
    public Double evaluate(String versionId) {
        try {
            GovernedVersionEntity entity = governedVersionRepo.findById(versionId).orElse(null);
            if (entity == null) {
                log.debug("Version {} not registered in governed versions", versionId);
                return null;
            }

            String expectedSha256 = entity.getSha256();
            if (expectedSha256 == null || expectedSha256.isBlank()) {
                log.debug("No expected SHA-256 registered for version {}", versionId);
                return null;
            }

            String sourcePath = entity.getSourcePath();
            if (sourcePath == null || sourcePath.isBlank()) {
                log.warn("Source path missing for version {}", versionId);
                return 0.0;
            }

            Path filePath = Paths.get(sourcePath);
            if (!Files.exists(filePath) || Files.isDirectory(filePath)) {
                log.warn("Model file missing at {} for version {}", sourcePath, versionId);
                return 0.0;
            }

            String actualSha256 = GovernanceService.computeFileSha256(filePath);
            if (expectedSha256.equalsIgnoreCase(actualSha256)) {
                return 1.0;
            } else {
                log.warn("SHA-256 mismatch for version {}: expected {}, got {}",
                        versionId, expectedSha256, actualSha256);
                return 0.0;
            }
        } catch (Exception e) {
            log.warn("File integrity evaluation failed for version {}: {}", versionId, e.getMessage());
            return null;
        }
    }
}
