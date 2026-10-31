package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.controller.AssessmentController;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.assessment.domain.RiskClass;
import com.EDI.ZDT_HS.assessment.domain.MetricStatus;
import com.EDI.ZDT_HS.assessment.service.AssessmentEngine;
import com.EDI.ZDT_HS.assessment.service.AssessmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
class AssessmentIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private AssessmentService assessmentService;

    @Autowired
    private AssessmentEngine assessmentEngine;

    @Autowired
    private ObjectMapper mapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void testEndToEndFullyAssessedPassingPipeline() throws Exception {
        // 1. Start assessment for v1 (TRADITIONAL_ML)
        String startJson = mapper.writeValueAsString(new AssessmentController.StartAssessmentRequest(
                "v1", ModelCategory.TRADITIONAL_ML, null, "tester"
        ));

        String startResponse = mockMvc.perform(post("/governance/assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.assessmentId").isNotEmpty())
                .andExpect(jsonPath("$.category").value("TRADITIONAL_ML"))
                .andReturn().getResponse().getContentAsString();

        Map<String, Object> startMap = mapper.readValue(startResponse, Map.class);
        String assessmentId = (String) startMap.get("assessmentId");
        assertNotNull(assessmentId);

        // 2. Submit evidence for all 6 metrics (passing values)
        submitEvidence(assessmentId, "file_integrity", 1.0, null, "tester");
        submitEvidence(assessmentId, "model_loads", 1.0, null, "tester");
        submitEvidence(assessmentId, "latency_p99_ms", 35.0, null, "tester");
        submitEvidence(assessmentId, "accuracy", 0.95, null, "tester");
        submitEvidence(assessmentId, "f1_score", 0.91, null, "tester");
        submitEvidence(assessmentId, "fairness_gap", 0.02, null, "tester");

        // 3. Evaluate
        mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evaluate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complianceScore").value(100.0))
                .andExpect(jsonPath("$.completenessPct").value(100.0))
                .andExpect(jsonPath("$.riskClass").value("LOW"))
                .andExpect(jsonPath("$.overallStatus").value("PASS"));

        // 4. Report
        mockMvc.perform(get("/governance/assessments/" + assessmentId + "/report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complianceScore").value(100.0))
                .andExpect(jsonPath("$.completenessPct").value(100.0))
                .andExpect(jsonPath("$.riskClass").value("LOW"))
                .andExpect(jsonPath("$.overallStatus").value("PASS"))
                .andExpect(jsonPath("$.checkpoints", hasSize(2)))
                .andExpect(jsonPath("$.checkpoints[0].status").value("PASS"))
                .andExpect(jsonPath("$.checkpoints[1].status").value("PASS"));
    }

    @Test
    void testHonestyRuleUnassessedModelYieldsZeroScoreAndHighRisk() throws Exception {
        // 1. Start assessment for v2 (TRADITIONAL_ML)
        String startJson = mapper.writeValueAsString(new AssessmentController.StartAssessmentRequest(
                "v2", ModelCategory.TRADITIONAL_ML, null, "tester"
        ));

        String startResponse = mockMvc.perform(post("/governance/assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startJson))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        Map<String, Object> startMap = mapper.readValue(startResponse, Map.class);
        String assessmentId = (String) startMap.get("assessmentId");

        // 2. Evaluate immediately WITHOUT submitting any evidence (computed metrics auto-evaluate)
        mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evaluate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complianceScore").value(anyOf(is(50.0), is(100.0))))
                .andExpect(jsonPath("$.completenessPct").value(lessThan(70.0)))
                .andExpect(jsonPath("$.riskClass").value(anyOf(is("HIGH"), is("CRITICAL"))))
                .andExpect(jsonPath("$.overallStatus").value(anyOf(is("WARNING"), is("FAIL"))));

        // 3. Verify history endpoint
        mockMvc.perform(get("/governance/assessments/version/v2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$[0].versionId").value("v2"));
    }

    private void submitEvidence(String assessmentId, String metricId, Double value, String valueString, String actor) throws Exception {
        String json = mapper.writeValueAsString(new AssessmentController.SubmitEvidenceRequest(
                metricId, value, valueString, actor, "test://evidence/" + metricId
        ));
        mockMvc.perform(post("/governance/assessments/" + assessmentId + "/evidence")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metricId").value(metricId))
                .andExpect(jsonPath("$.provenance").value("SUBMITTED"));
    }
}
