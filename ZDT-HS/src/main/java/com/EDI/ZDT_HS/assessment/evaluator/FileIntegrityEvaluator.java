package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;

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

            String actualSha256 = computeSha256(filePath);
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

    private String computeSha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream is = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = is.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        byte[] hashBytes = digest.digest();
        StringBuilder sb = new StringBuilder(64);
        for (byte b : hashBytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
