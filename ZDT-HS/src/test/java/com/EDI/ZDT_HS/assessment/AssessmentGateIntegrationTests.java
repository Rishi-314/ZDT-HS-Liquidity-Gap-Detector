package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.config.AssessmentGateProperties;
import com.EDI.ZDT_HS.assessment.controller.AssessmentController;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.domain.AuditEventEntity;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class AssessmentGateIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private AuditEventRepository auditRepo;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private AssessmentGateProperties gateProperties;

    private MockMvc mockMvc;

    private static final String VERSION_ID = "gate-v3-" + System.currentTimeMillis();
    private static final String MODEL_PATH = "src/main/resources/models/model-v3.onnx";
    private static String assessmentId;

    @BeforeEach
    void setup() {
        gateProperties.getGate().setEnabled(true);
        gateProperties.getGate().setWarningBlocks(false);
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        gateProperties.getGate().setEnabled(false);
        gateProperties.getGate().setWarningBlocks(false);
    }

    @Test
    @Order(1)
    void test1_swapDeniedForUnassessedModel() throws Exception {
        // 1. Load model into runtime
        mockMvc.perform(post("/admin/models/load")
                        .param("versionId", VERSION_ID)
                        .param("path", MODEL_PATH))
                .andExpect(status().isOk());

        // 2. Register version in governance
        mockMvc.perform(post("/governance/versions")
                        .param("versionId", VERSION_ID)
                        .param("path", MODEL_PATH)
                        .param("actor", "alice")
                        .param("reason", "gate-test"))
                .andExpect(status().isOk());

        // 3. Validate and approve in governance
        mockMvc.perform(post("/governance/versions/" + VERSION_ID + "/validate")
                        .param("actor", "bob"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/governance/versions/" + VERSION_ID + "/approve")
                        .param("actor", "bob"))
                .andExpect(status().isOk());

        // 4. Attempt swap before assessment -> expect HTTP 409
        MvcResult swapResult = mockMvc.perform(post("/admin/models/swap")
                        .param("versionId", VERSION_ID))
                .andExpect(status().isConflict())
                .andReturn();

        String body = swapResult.getResponse().getContentAsString();
        JsonNode swapError = mapper.readTree(body);
        assertEquals("swap_denied", swapError.path("error").asText());
        assertTrue(swapError.path("message").asText().contains("assessment"),
                "Message should contain 'assessment': " + swapError.path("message").asText());

        // 5. Current version is still v1 or v2 (not VERSION_ID)
        MvcResult currentResult = mockMvc.perform(get("/admin/models/current"))
                .andExpect(status().isOk())
                .andReturn();
        String currentVersion = currentResult.getResponse().getContentAsString();
        assertNotEquals(VERSION_ID, currentVersion);

        // 6. Verify audit event
        List<AuditEventEntity> events = auditRepo.findAllByOrderBySeqAsc();
        boolean deniedFound = events.stream()
                .anyMatch(e -> "ASSESSMENT_GATE_DENIED".equals(e.getEventType()) && VERSION_ID.equals(e.getVersionId()));
        assertTrue(deniedFound, "Audit trail must contain ASSESSMENT_GATE_DENIED for " + VERSION_ID);
    }

    @Test
    @Order(2)
    void test2_swapAllowedAfterFullAssessment() throws Exception {
        // 1. Start assessment
        AssessmentController.StartAssessmentRequest startReq = new AssessmentController.StartAssessmentRequest(
                VERSION_ID, ModelCategory.TRADITIONAL_ML, null, "tester"
        );
        String startJson = mapper.writeValueAsString(startReq);

        MvcResult startResult = mockMvc.perform(post("/governance/assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assessmentId").isNotEmpty())
                .andReturn();

        JsonNode startNode = mapper.readTree(startResult.getResponse().getContentAsString());
        assessmentId = startNode.path("assessmentId").asText();
        assertNotNull(assessmentId);

        // 2. Submit required metrics: accuracy=0.95, f1_score=0.91, fairness_gap=0.02
        submitEvidence("accuracy", 0.95);
        submitEvidence("f1_score", 0.91);
        submitEvidence("fairness_gap", 0.02);

        // 3. Evaluate assessment
        MvcResult evalResult = mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evaluate"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode evalNode = mapper.readTree(evalResult.getResponse().getContentAsString());
        String overallStatus = evalNode.path("overallStatus").asText();
        assertNotEquals("FAIL", overallStatus);
        assertEquals(100.0, evalNode.path("completenessPct").asDouble(), 0.01);

        // 4. Swap now succeeds
        mockMvc.perform(post("/admin/models/swap")
                        .param("versionId", VERSION_ID))
                .andExpect(status().isOk());

        // 5. Current version is now VERSION_ID
        MvcResult currentResult = mockMvc.perform(get("/admin/models/current"))
                .andExpect(status().isOk())
                .andReturn();
        String currentVersion = currentResult.getResponse().getContentAsString();
        assertEquals(VERSION_ID, currentVersion);
    }

    private void submitEvidence(String metricId, double value) throws Exception {
        AssessmentController.SubmitEvidenceRequest req = new AssessmentController.SubmitEvidenceRequest(
                metricId, value, String.valueOf(value), "tester", "eval-report"
        );
        mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evidence")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(req)))
                .andExpect(status().isOk());
    }
}
