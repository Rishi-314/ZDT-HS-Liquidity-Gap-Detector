package com.EDI.ZDT_HS.governance;

import com.EDI.ZDT_HS.assessment.config.AssessmentGateProperties;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GovernanceControllerTests {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    @Autowired
    private NaiveVersionManager versionManager;

    @Autowired
    private AssessmentGateProperties gateProperties;

    private boolean prevGateEnabled;

    @BeforeAll
    static void cleanupTestArtifacts(
            @Autowired GovernedVersionRepository versionRepo) {
        versionRepo.findById("rest-v4").ifPresent(versionRepo::delete);
    }

    @BeforeEach
    void setup() {
        prevGateEnabled = gateProperties.getGate().isEnabled();
        gateProperties.getGate().setEnabled(false);
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        gateProperties.getGate().setEnabled(prevGateEnabled);
    }

    @Test
    @Order(1)
    void testA_listBootstrappedVersions() throws Exception {
        mockMvc.perform(get("/governance/versions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(2))))
                .andExpect(jsonPath("$[?(@.versionId == 'v1')].status", hasItem("APPROVED")))
                .andExpect(jsonPath("$[?(@.versionId == 'v2')].status", hasItem("APPROVED")));
    }

    @Test
    @Order(2)
    void testB_registerVersion() throws Exception {
        Path src = Paths.get("src/main/resources/models/model-v1.onnx");
        Path dest = Paths.get("src/main/resources/models/model-rest-v4.onnx");
        Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);

        mockMvc.perform(post("/governance/versions")
                        .param("versionId", "rest-v4")
                        .param("path", "src/main/resources/models/model-rest-v4.onnx")
                        .param("actor", "alice")
                        .param("reason", "testing-rest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionId").value("rest-v4"))
                .andExpect(jsonPath("$.status").value("REGISTERED"))
                .andExpect(jsonPath("$.registeredBy").value("alice"));
    }

    @Test
    @Order(3)
    void testC_denyUnapprovedSwap() throws Exception {
        String activeBefore = versionManager.getCurrentVersionId();

        mockMvc.perform(post("/admin/models/swap")
                        .param("versionId", "rest-v4"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("swap_denied"))
                .andExpect(jsonPath("$.version_id").value("rest-v4"))
                .andExpect(jsonPath("$.reason", containsString("REGISTERED")));

        assertEquals(activeBefore, versionManager.getCurrentVersionId());
    }

    @Test
    @Order(4)
    void testD_validateAndApprove() throws Exception {
        mockMvc.perform(post("/governance/versions/rest-v4/validate")
                        .param("actor", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VALIDATED"))
                .andExpect(jsonPath("$.validationStatus").value("PASSED"));

        // Self-approval denied
        mockMvc.perform(post("/governance/versions/rest-v4/approve")
                        .param("actor", "alice")
                        .param("comment", "self approval"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("conflict"));

        // Bob approves
        mockMvc.perform(post("/governance/versions/rest-v4/approve")
                        .param("actor", "bob")
                        .param("comment", "approved by bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approvedBy").value("bob"));

        // Swap now succeeds
        mockMvc.perform(post("/admin/models/swap")
                        .param("versionId", "rest-v4"))
                .andExpect(status().isOk());

        assertEquals("rest-v4", versionManager.getCurrentVersionId());
    }

    @Test
    @Order(5)
    void testE_auditAndVerify() throws Exception {
        mockMvc.perform(get("/governance/audit/verify"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.message").value("chain OK"));

        mockMvc.perform(get("/governance/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(5))))
                .andExpect(jsonPath("$[0].seq").value(1))
                .andExpect(jsonPath("$[0].prevHash").value(AuditWriter.GENESIS));
    }

    @Test
    @Order(6)
    void testF_notFoundEndpoint() throws Exception {
        mockMvc.perform(get("/governance/versions/unknown-model-xyz"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"))
                .andExpect(jsonPath("$.status").value(404));
    }
}
