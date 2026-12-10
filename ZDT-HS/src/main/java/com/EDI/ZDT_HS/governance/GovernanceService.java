package com.EDI.ZDT_HS.governance;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.assessment.repository.AssessmentRepository;
import com.EDI.ZDT_HS.assessment.service.AssessmentEngine;
import com.EDI.ZDT_HS.assessment.service.AssessmentService;
import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.domain.GovernanceStatus;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
public class GovernanceService {

    private static final Logger log = LoggerFactory.getLogger(GovernanceService.class);

    private final GovernedVersionRepository repo;
    private final AuditWriter audit;
    private final NaiveVersionManager versionManager;
    private final ZdtConfig config;
    private final ObjectMapper mapper;
    private AssessmentRepository assessmentRepo;
    private AssessmentService assessmentService;
    private AssessmentEngine assessmentEngine;

    public GovernanceService(
            GovernedVersionRepository repo,
            AuditWriter audit,
            NaiveVersionManager versionManager,
            ZdtConfig config,
            ObjectMapper mapper) {
        this.repo = repo;
        this.audit = audit;
        this.versionManager = versionManager;
        this.config = config;
        this.mapper = mapper;
    }

    @Autowired(required = false)
    void setAssessmentComponents(
            AssessmentRepository assessmentRepo,
            AssessmentService assessmentService,
            AssessmentEngine assessmentEngine) {
        this.assessmentRepo = assessmentRepo;
        this.assessmentService = assessmentService;
        this.assessmentEngine = assessmentEngine;
    }

    @Transactional
    public GovernedVersionEntity register(
            String versionId, String path, String actor, String reason) throws Exception {
        if (versionId == null || versionId.trim().isEmpty()) {
            throw new IllegalArgumentException("versionId cannot be empty");
        }
        if (path == null || path.trim().isEmpty()) {
            throw new IllegalArgumentException("path cannot be empty");
        }
        if (actor == null || actor.trim().isEmpty()) {
            throw new IllegalArgumentException("actor cannot be empty");
        }

        Path filePath = Paths.get(path);
        if (!Files.exists(filePath) || Files.isDirectory(filePath)) {
            throw new IllegalArgumentException("Model file does not exist at path: " + path);
        }

        if (repo.existsById(versionId)) {
            throw new IllegalStateException("Version already registered: " + versionId);
        }

        // Load new version through existing version manager as standby (not activated)
        versionManager.loadVersion(versionId, path);

        String sha256 = null;
        try {
            sha256 = computeFileSha256(filePath);
        } catch (Exception e) {
            log.warn("Could not compute SHA-256 for {}: {}", path, e.getMessage());
        }

        String inputShape = null;
        String outputShape = null;
        for (ModelVersion mv : versionManager.getLoadedVersions()) {
            if (mv.getVersionId().equals(versionId)) {
                try {
                    inputShape = extractShape(mv.getSession().getInputInfo());
                    outputShape = extractShape(mv.getSession().getOutputInfo());
                } catch (Exception ignored) {}
                break;
            }
        }

        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId(versionId);
        entity.setStatus(GovernanceStatus.REGISTERED);
        entity.setSha256(sha256);
        entity.setSourcePath(path);
        entity.setInputShape(inputShape);
        entity.setOutputShape(outputShape);
        entity.setRegisteredBy(actor);
        entity.setRegisteredAt(Instant.now());
        entity.setChangeReason(reason);

        try {
            GovernedVersionEntity saved = repo.saveAndFlush(entity);
            audit.append("MODEL_REGISTERED", versionId, actor, Map.of(
                "sourcePath", path,
                "reason", reason != null ? reason : ""
            ));
            return saved;
        } catch (Exception ex) {
            // Evict standby model if database save or audit append fails
            for (ModelVersion mv : versionManager.getLoadedVersions()) {
                if (mv.getVersionId().equals(versionId)) {
                    try { mv.markForEviction(); } catch (Exception ignored) {}
                    break;
                }
            }
            throw ex;
        }
    }

    @Transactional
    public GovernedVersionEntity validate(String versionId, String actor) {
        if (actor == null || actor.trim().isEmpty()) {
            throw new IllegalArgumentException("actor cannot be empty");
        }
        GovernedVersionEntity entity = repo.findById(versionId)
                .orElseThrow(() -> new VersionNotFoundException(versionId));

        if (entity.getStatus() == GovernanceStatus.VALIDATION_FAILED) {
            transition(entity, GovernanceStatus.REGISTERED, actor);
        }

        ModelVersion loadedMv = versionManager.getLoadedVersions().stream()
                .filter(mv -> mv.getVersionId().equals(versionId) && mv.isActive())
                .findFirst()
                .orElse(null);

        if (loadedMv == null || loadedMv.getSession() == null) {
            return failValidation(entity, actor, "Model not loaded in runtime", false, false, false);
        }

        // Verify SHA-256 file integrity if expected hash and source path are present
        boolean shaVerified = false;
        if (entity.getSourcePath() != null && !entity.getSourcePath().isBlank()) {
            Path srcPath = Paths.get(entity.getSourcePath());
            if (!Files.isRegularFile(srcPath)) {
                return failValidation(entity, actor, "Model file missing at " + entity.getSourcePath(), false, false, false);
            }
            try {
                String actualSha = computeFileSha256(srcPath);
                if (entity.getSha256() != null && !entity.getSha256().isBlank()
                        && !entity.getSha256().equalsIgnoreCase(actualSha)) {
                    return failValidation(entity, actor,
                            "SHA-256 integrity mismatch (expected " + entity.getSha256() + ", got " + actualSha + ")",
                            false, false, false);
                }
                if (entity.getSha256() == null || entity.getSha256().isBlank()) {
                    entity.setSha256(actualSha);
                }
                shaVerified = true;
            } catch (Exception e) {
                return failValidation(entity, actor, "Failed computing SHA-256: " + e.getMessage(), false, false, false);
            }
        }

        // Readiness & dry-run verification through lease-pinned session
        boolean readinessVerified = false;
        boolean dryRunVerified = false;
        ModelVersion.Lease lease = null;
        try {
            lease = loadedMv.acquire();
            OrtSession session = loadedMv.getSession();
            Map<String, NodeInfo> inputsInfo = session.getInputInfo();
            Map<String, NodeInfo> outputsInfo = session.getOutputInfo();
            if (inputsInfo == null || inputsInfo.isEmpty() || outputsInfo == null || outputsInfo.isEmpty()) {
                return failValidation(entity, actor, "Model session exposes empty input or output metadata", shaVerified, false, false);
            }
            if (entity.getInputShape() == null || entity.getInputShape().isBlank()) {
                entity.setInputShape(extractShape(inputsInfo));
            }
            if (entity.getOutputShape() == null || entity.getOutputShape().isBlank()) {
                entity.setOutputShape(extractShape(outputsInfo));
            }
            readinessVerified = true;

            String inputName = inputsInfo.keySet().iterator().next();
            NodeInfo firstInput = inputsInfo.get(inputName);
            if (firstInput != null && firstInput.getInfo() instanceof TensorInfo ti) {
                long[] rawShape = ti.getShape();
                long[] concreteShape = new long[rawShape.length];
                long total = 1L;
                for (int i = 0; i < rawShape.length; i++) {
                    concreteShape[i] = rawShape[i] <= 0 ? 1L : rawShape[i];
                    total *= concreteShape[i];
                }
                int maxFloats = config.getModel() != null ? config.getModel().getMaxInputFloats() : 1_000_000;
                if (total > 0 && total <= maxFloats) {
                    float[] zeros = new float[(int) total];
                    try (OnnxTensor tensor = OnnxTensor.createTensor(loadedMv.getEnvironment(), FloatBuffer.wrap(zeros), concreteShape);
                         OrtSession.Result res = session.run(Collections.singletonMap(inputName, tensor))) {
                        dryRunVerified = res.size() > 0;
                    }
                }
            }
        } catch (Exception e) {
            return failValidation(entity, actor, "Model readiness/dry-run check failed: " + e.getMessage(), shaVerified, readinessVerified, false);
        } finally {
            if (lease != null) {
                lease.release();
            }
        }

        transition(entity, GovernanceStatus.VALIDATED, actor);
        entity.setValidationStatus("PASSED");

        Map<String, Object> report = new TreeMap<>();
        report.put("status", "PASSED");
        report.put("versionId", versionId);
        report.put("sourcePath", entity.getSourcePath());
        report.put("validatedBy", actor);
        report.put("validatedAt", Instant.now().toString());
        report.put("sha256Verified", shaVerified);
        report.put("readinessVerified", readinessVerified);
        report.put("dryRunVerified", dryRunVerified);
        if (entity.getSha256() != null) report.put("sha256", entity.getSha256());
        if (entity.getInputShape() != null) report.put("inputShape", entity.getInputShape());
        if (entity.getOutputShape() != null) report.put("outputShape", entity.getOutputShape());

        try {
            entity.setValidationReport(mapper.writeValueAsString(report));
        } catch (Exception e) {
            entity.setValidationReport("{\"status\":\"PASSED\"}");
        }

        GovernedVersionEntity saved = repo.saveAndFlush(entity);
        audit.append("MODEL_VALIDATED", versionId, actor, Map.of(
                "status", "PASSED",
                "sha256Verified", shaVerified,
                "readinessVerified", readinessVerified,
                "dryRunVerified", dryRunVerified
        ));
        return saved;
    }

    private GovernedVersionEntity failValidation(
            GovernedVersionEntity entity, String actor, String reason,
            boolean shaVerified, boolean readinessVerified, boolean dryRunVerified) {
        transition(entity, GovernanceStatus.VALIDATION_FAILED, actor);
        entity.setValidationStatus("FAILED");
        Map<String, Object> report = new TreeMap<>();
        report.put("status", "FAILED");
        report.put("reason", reason);
        report.put("sha256Verified", shaVerified);
        report.put("readinessVerified", readinessVerified);
        report.put("dryRunVerified", dryRunVerified);
        try {
            entity.setValidationReport(mapper.writeValueAsString(report));
        } catch (Exception e) {
            entity.setValidationReport("{\"status\":\"FAILED\",\"reason\":\"" + reason.replace("\"", "'") + "\"}");
        }
        repo.saveAndFlush(entity);
        audit.append("MODEL_VALIDATION_FAILED", entity.getVersionId(), actor, Map.of("reason", reason));
        return entity;
    }

    @Transactional
    public GovernedVersionEntity approve(String versionId, String actor, String comment) {
        if (actor == null || actor.trim().isEmpty()) {
            throw new IllegalArgumentException("actor cannot be empty");
        }
        GovernedVersionEntity entity = repo.findById(versionId)
                .orElseThrow(() -> new VersionNotFoundException(versionId));

        if (entity.getRegisteredBy() != null && entity.getRegisteredBy().trim().equalsIgnoreCase(actor.trim())) {
            throw new IllegalStateException("Self-approval is forbidden: registrant ("
                    + entity.getRegisteredBy() + ") and approver (" + actor + ") cannot be the same");
        }

        transition(entity, GovernanceStatus.APPROVED, actor);
        entity.setApprovedBy(actor);
        entity.setApprovedAt(Instant.now());
        entity.setApprovalComment(comment != null ? comment : "");

        GovernedVersionEntity saved = repo.saveAndFlush(entity);
        audit.append("MODEL_APPROVED", versionId, actor,
            Map.of("comment", comment != null ? comment : ""));
        return saved;
    }

    @Transactional
    public GovernedVersionEntity reject(String versionId, String actor, String reason) {
        if (actor == null || actor.trim().isEmpty()) {
            throw new IllegalArgumentException("actor cannot be empty");
        }
        if (reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("Rejection reason cannot be empty");
        }
        GovernedVersionEntity entity = repo.findById(versionId)
                .orElseThrow(() -> new VersionNotFoundException(versionId));

        transition(entity, GovernanceStatus.REJECTED, actor);
        entity.setRejectedBy(actor);
        entity.setRejectionReason(reason);

        GovernedVersionEntity saved = repo.saveAndFlush(entity);
        audit.append("MODEL_REJECTED", versionId, actor, Map.of("reason", reason));
        return saved;
    }

    public GovernedVersionEntity get(String versionId) {
        return repo.findById(versionId)
                .orElseThrow(() -> new VersionNotFoundException(versionId));
    }

    public List<GovernedVersionEntity> list() {
        return repo.findAllByOrderByRegisteredAtDesc();
    }

    @Transactional
    public void bootstrapLoadedVersions() {
        // Bootstrap configured models
        if (config.getModels() != null) {
            for (Map.Entry<String, ZdtConfig.ModelSpec> entry : config.getModels().entrySet()) {
                String id = entry.getKey();
                String path = entry.getValue().getPath();
                bootstrapSingle(id, path);
            }
        }
        // Bootstrap any other loaded version in versionManager
        for (ModelVersion mv : versionManager.getLoadedVersions()) {
            String id = mv.getVersionId();
            bootstrapSingle(id, null);
        }
    }

    private void bootstrapSingle(String versionId, String sourcePath) {
        if (repo.existsById(versionId)) {
            return;
        }

        GovernedVersionEntity entity = new GovernedVersionEntity();
        entity.setVersionId(versionId);
        entity.setStatus(GovernanceStatus.APPROVED);
        entity.setSourcePath(sourcePath);
        entity.setRegisteredBy("system:bootstrap");
        entity.setRegisteredAt(Instant.now());
        entity.setChangeReason("Bootstrap pre-existing model");
        entity.setValidationStatus("PASSED");
        entity.setValidationReport("{\"status\":\"PASSED\",\"reason\":\"bootstrap\"}");
        entity.setApprovedBy("system:bootstrap");
        entity.setApprovedAt(Instant.now());
        entity.setApprovalComment("Pre-existing loaded version auto-approved");

        if (sourcePath != null) {
            try {
                Path p = Paths.get(sourcePath);
                if (Files.exists(p)) {
                    entity.setSha256(computeFileSha256(p));
                }
            } catch (Exception ignored) {}
        }

        for (ModelVersion mv : versionManager.getLoadedVersions()) {
            if (mv.getVersionId().equals(versionId)) {
                try {
                    entity.setInputShape(extractShape(mv.getSession().getInputInfo()));
                    entity.setOutputShape(extractShape(mv.getSession().getOutputInfo()));
                } catch (Exception ignored) {}
                break;
            }
        }

        repo.saveAndFlush(entity);
        audit.append("MODEL_BOOTSTRAPPED", versionId, "system:bootstrap", Map.of(
            "status", "APPROVED",
            "path", sourcePath != null ? sourcePath : ""
        ));
        ensureBaselineAssessment(versionId);
        log.info("Bootstrapped model version {} as APPROVED", versionId);
    }

    private void ensureBaselineAssessment(String versionId) {
        if (assessmentRepo == null || assessmentService == null || assessmentEngine == null) {
            return;
        }
        try {
            if (assessmentRepo.findTopByVersionIdOrderByStartedAtDesc(versionId).isEmpty()) {
                var started = assessmentService.start(versionId, ModelCategory.OTHER, "bootstrap-baseline", "system:bootstrap");
                assessmentEngine.evaluate(started.getId());
            }
        } catch (Exception e) {
            log.warn("Could not run baseline assessment for bootstrapped version {}: {}", versionId, e.getMessage());
        }
    }

    private void transition(
            GovernedVersionEntity entity,
            GovernanceStatus target,
            String actor) {
        GovernanceStatus current = entity.getStatus();

        if (!GovernanceTransitions.isLegal(current, target)) {
            throw new IllegalStateException(
                "Illegal governance transition: " + current + " -> " + target);
        }

        entity.setStatus(target);
    }

    private String extractShape(Map<String, NodeInfo> infoMap) {
        if (infoMap == null || infoMap.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (var entry : infoMap.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(entry.getKey()).append(": ");
            if (entry.getValue().getInfo() instanceof TensorInfo ti) {
                sb.append(Arrays.toString(ti.getShape()));
            } else {
                sb.append(entry.getValue().getInfo().toString());
            }
        }
        String s = sb.toString();
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    public static String computeFileSha256(Path file) throws Exception {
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
