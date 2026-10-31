package com.EDI.ZDT_HS.assessment.evaluator;

import com.EDI.ZDT_HS.assessment.controller.AssessmentController;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AssessmentEvaluatorIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ObjectMapper mapper;

    private MockMvc mockMvc;
    private static String assessmentId;

    @BeforeEach
    void setup() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    @Order(1)
    void testFourEvaluatorsRunEndToEnd() throws Exception {
        // 1. Start assessment on v1 (TRADITIONAL_ML)
        String startJson = mapper.writeValueAsString(new AssessmentController.StartAssessmentRequest(
                "v1", ModelCategory.TRADITIONAL_ML, null, "tester"
        ));

        String startResponse = mockMvc.perform(post("/governance/assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assessmentId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        Map<String, Object> map = mapper.readValue(startResponse, Map.class);
        assessmentId = (String) map.get("assessmentId");
        assertNotNull(assessmentId);

        // 2. Do NOT submit any evidence; invoke evaluate
        String evalResponse = mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evaluate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riskClass").value("HIGH"))
                .andReturn().getResponse().getContentAsString();

        System.out.println("EVALUATE_V1_RESPONSE_START");
        System.out.println(evalResponse);
        System.out.println("EVALUATE_V1_RESPONSE_END");

        // 3. Inspect report
        String reportResponse = mockMvc.perform(get("/governance/assessments/" + assessmentId + "/report"))
                .andExpect(status().isOk())
                // Verify file_integrity -> 1.0, COMPUTED, PASS
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='file_integrity')].valueDouble").value(hasItem(1.0)))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='file_integrity')].provenance").value(hasItem("COMPUTED")))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='file_integrity')].status").value(hasItem("PASS")))
                // Verify model_loads -> 1.0, COMPUTED, PASS
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='model_loads')].valueDouble").value(hasItem(1.0)))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='model_loads')].provenance").value(hasItem("COMPUTED")))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='model_loads')].status").value(hasItem("PASS")))
                // Verify latency_p99_ms -> non-null, COMPUTED
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='latency_p99_ms')].valueDouble").value(hasItem(notNullValue())))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='latency_p99_ms')].provenance").value(hasItem("COMPUTED")))
                // Verify input_shape_match -> 1.0, COMPUTED, PASS
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='input_shape_match')].valueDouble").value(hasItem(1.0)))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='input_shape_match')].provenance").value(hasItem("COMPUTED")))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='input_shape_match')].status").value(hasItem("PASS")))
                // Verify submitted metrics without evidence -> NOT_ASSESSED
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='accuracy')].status").value(hasItem("NOT_ASSESSED")))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='f1_score')].status").value(hasItem("NOT_ASSESSED")))
                .andExpect(jsonPath("$.checkpoints[*].metrics[?(@.metricId=='fairness_gap')].status").value(hasItem("NOT_ASSESSED")))
                // Verify riskClass is HIGH (accuracy is CRITICAL and NOT_ASSESSED)
                .andExpect(jsonPath("$.riskClass").value("HIGH"))
                .andReturn().getResponse().getContentAsString();

        System.out.println("REPORT_V1_RESPONSE_START");
        System.out.println(reportResponse);
        System.out.println("REPORT_V1_RESPONSE_END");

        Map<String, Object> reportMap = mapper.readValue(reportResponse, Map.class);
        Double completeness = ((Number) reportMap.get("completenessPct")).doubleValue();
        assertTrue(completeness > 0.0 && completeness < 100.0,
                "Completeness must be strictly between 0% and 100%: was " + completeness);
    }

    @Test
    @Order(2)
    void testFullyAssessedPassesAfterEvidenceSubmission() throws Exception {
        assertNotNull(assessmentId, "Assessment ID from test 1 must exist");

        // Submit evidence for the 3 submitted metrics
        submitEvidence(assessmentId, "accuracy", 0.95, null, "tester");
        submitEvidence(assessmentId, "f1_score", 0.91, null, "tester");
        submitEvidence(assessmentId, "fairness_gap", 0.02, null, "tester");

        // Re-evaluate
        mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evaluate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complianceScore").value(100.0))
                .andExpect(jsonPath("$.completenessPct").value(100.0))
                .andExpect(jsonPath("$.riskClass").value("LOW"))
                .andExpect(jsonPath("$.overallStatus").value("PASS"));

        // Report
        mockMvc.perform(get("/governance/assessments/" + assessmentId + "/report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complianceScore").value(100.0))
                .andExpect(jsonPath("$.completenessPct").value(100.0))
                .andExpect(jsonPath("$.riskClass").value("LOW"))
                .andExpect(jsonPath("$.overallStatus").value("PASS"));
    }

    private void submitEvidence(String asmId, String metricId, Double value, String valueString, String actor) throws Exception {
        String json = mapper.writeValueAsString(new AssessmentController.SubmitEvidenceRequest(
                metricId, value, valueString, actor, "test://evidence/" + metricId
        ));
        mockMvc.perform(post("/governance/assessments/" + asmId + "/evidence")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value(metricId))
                .andExpect(jsonPath("$.provenance").value("SUBMITTED"));
    }
}
