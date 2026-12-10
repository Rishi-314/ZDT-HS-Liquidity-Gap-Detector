package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.assessment.config.AssessmentGateProperties;
import com.EDI.ZDT_HS.domain.AuditEventEntity;
import com.EDI.ZDT_HS.domain.GovernanceStatus;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GovernanceIntegrationTests {

    @Autowired
    private GovernanceService service;

    @Autowired
    private AuditVerifier verifier;

    @Autowired
    private AuditEventRepository auditRepo;

    @Autowired
    private GovernedVersionRepository versionRepo;

    @Autowired
    private NaiveVersionManager versionManager;

    @Autowired
    private AssessmentGateProperties gateProperties;

    private boolean prevGateEnabled;

    @BeforeEach
    void disableAssessmentGateForGovernanceOnlyTests() {
        prevGateEnabled = gateProperties.getGate().isEnabled();
        gateProperties.getGate().setEnabled(false);
    }

    @AfterEach
    void restoreAssessmentGate() {
        gateProperties.getGate().setEnabled(prevGateEnabled);
    }

    @BeforeAll
    static void resetCleanState(
            @Autowired GovernedVersionRepository versionRepo,
            @Autowired AuditEventRepository auditRepo,
            @Autowired GovernanceService service) {
        versionRepo.deleteAll();
        auditRepo.deleteAll();
        service.bootstrapLoadedVersions();
    }

    @Test
    @Order(1)
    void testA_bootstrapExistingVersions() {
        // v1 and v2 should be bootstrapped as APPROVED
        GovernedVersionEntity v1 = service.get("v1");
        assertNotNull(v1);
        assertEquals(GovernanceStatus.APPROVED, v1.getStatus());
        assertEquals("system:bootstrap", v1.getApprovedBy());

        GovernedVersionEntity v2 = service.get("v2");
        assertNotNull(v2);
        assertEquals(GovernanceStatus.APPROVED, v2.getStatus());
        assertEquals("system:bootstrap", v2.getApprovedBy());

        // Verify audit chain is initially valid
        AuditVerifier.VerifyResult initialVerify = verifier.verify();
        assertTrue(initialVerify.ok(), "Initial audit chain must be valid: " + initialVerify.message());
    }

    @Test
    @Order(2)
    void testB_registerNewVersion() throws Exception {
        // Copy model-v1.onnx to model-v3.onnx
        Path src = Paths.get("src/main/resources/models/model-v1.onnx");
        Path dest = Paths.get("src/main/resources/models/model-v3.onnx");
        Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);

        GovernedVersionEntity v3 = service.register(
                "v3",
                "src/main/resources/models/model-v3.onnx",
                "alice",
                "new-release");

        assertNotNull(v3);
        assertEquals("v3", v3.getVersionId());
        assertEquals(GovernanceStatus.REGISTERED, v3.getStatus());
        assertEquals("alice", v3.getRegisteredBy());
        assertNotNull(v3.getSha256());
        assertNotNull(v3.getRegisteredAt());
    }

    @Test
    @Order(3)
    void testC_denyUnapprovedSwap() {
        String activeBefore = versionManager.getCurrentVersionId();

        // v3 is REGISTERED, swap must throw SwapDeniedException
        SwapDeniedException ex = assertThrows(SwapDeniedException.class, () -> {
            versionManager.swapTo("v3");
        });

        assertEquals("v3", ex.getVersionId());
        assertTrue(ex.getReason().contains("REGISTERED"));

        // Active version must remain unchanged
        assertEquals(activeBefore, versionManager.getCurrentVersionId());
    }

    @Test
    @Order(4)
    void testD_selfApprovalRejection() {
        // Alice registered v3; Alice attempting to approve must fail
        service.validate("v3", "alice");
        GovernedVersionEntity validated = service.get("v3");
        assertEquals(GovernanceStatus.VALIDATED, validated.getStatus());

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> {
            service.approve("v3", "alice", "self approval");
        });
        assertTrue(ex.getMessage().contains("Self-approval is forbidden"));
    }

    @Test
    @Order(5)
    void testE_validateApproveAndSwap() {
        // Bob approves v3
        GovernedVersionEntity approved = service.approve("v3", "bob", "looks good");
        assertEquals(GovernanceStatus.APPROVED, approved.getStatus());
        assertEquals("bob", approved.getApprovedBy());

        // Now swapTo("v3") must succeed
        versionManager.swapTo("v3");
        assertEquals("v3", versionManager.getCurrentVersionId());
    }

    @Test
    @Order(6)
    void testF_auditVerification() {
        AuditVerifier.VerifyResult result = verifier.verify();
        assertTrue(result.ok(), "Audit verification should pass: " + result.message());
        assertTrue(result.lastSeq() >= 4, "Should have multiple sequenced events");

        List<AuditEventEntity> events = auditRepo.findAllByOrderBySeqAsc();
        assertFalse(events.isEmpty());
        assertEquals(1L, events.get(0).getSeq());
        assertEquals(AuditWriter.GENESIS, events.get(0).getPrevHash());
    }

    @Test
    @Order(7)
    void testG_tamperDetection() {
        List<AuditEventEntity> events = auditRepo.findAllByOrderBySeqAsc();
        assertFalse(events.isEmpty());

        AuditEventEntity last = events.get(events.size() - 1);
        String originalPayload = last.getPayload();

        try {
            // Tamper with payload in database
            last.setPayload("{\"tampered\":true}");
            auditRepo.saveAndFlush(last);

            AuditVerifier.VerifyResult tamperedResult = verifier.verify();
            assertFalse(tamperedResult.ok(), "Verifier must detect tampering");
            assertEquals(last.getSeq(), tamperedResult.lastSeq());
            assertEquals("hash mismatch", tamperedResult.message());
        } finally {
            // Restore original payload
            last.setPayload(originalPayload);
            auditRepo.saveAndFlush(last);
        }

        // Must pass again after restoring
        AuditVerifier.VerifyResult restoredResult = verifier.verify();
        assertTrue(restoredResult.ok(), "Chain should be valid after restoring payload");
    }

    @Test
    @Order(8)
    void testH_invalidWorkflowAndTransitions() {
        // Duplicate registration
        assertThrows(IllegalStateException.class, () -> {
            service.register("v3", "src/main/resources/models/model-v3.onnx", "charlie", "dup");
        });

        // Unknown version
        assertThrows(VersionNotFoundException.class, () -> {
            service.get("non-existent");
        });

        // Rejection without reason
        assertThrows(IllegalArgumentException.class, () -> {
            service.reject("v3", "david", "");
        });

        // Illegal transition: APPROVED -> REGISTERED
        assertThrows(IllegalStateException.class, () -> {
            service.validate("v3", "david");
        });

        // Restart bootstrap idempotency: calling bootstrapLoadedVersions again should not create duplicate entries or events
        int versionCountBefore = service.list().size();
        int auditCountBefore = auditRepo.findAll().size();

        service.bootstrapLoadedVersions();

        int versionCountAfter = service.list().size();
        int auditCountAfter = auditRepo.findAll().size();

        assertEquals(versionCountBefore, versionCountAfter, "No new versions should be added on bootstrap rerun");
        assertEquals(auditCountBefore, auditCountAfter, "No new audit events should be added on bootstrap rerun");
    }
}
