package com.EDI.ZDT_HS.assessment;

import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.assessment.repository.*;
import com.EDI.ZDT_HS.assessment.service.FrameworkProfileSeeder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
class FrameworkIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private FrameworkProfileRepository profileRepo;

    @Autowired
    private CheckpointDefinitionRepository checkpointRepo;

    @Autowired
    private MetricDefinitionRepository metricRepo;

    @Autowired
    private AssessmentRepository assessmentRepo;

    @Autowired
    private CheckpointResultRepository checkpointResultRepo;

    @Autowired
    private MetricResultRepository metricResultRepo;

    @Autowired
    private RecommendationRuleRepository recommendationRepo;

    @Autowired
    private FrameworkProfileSeeder seeder;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void testAllFiveProfilesSeededAndIdempotent() {
        var profiles = profileRepo.findByActiveTrue();
        assertEquals(5, profiles.size(), "Should have 5 active category profiles seeded");

        for (ModelCategory cat : ModelCategory.values()) {
            assertTrue(profileRepo.findByCategoryAndActiveTrue(cat).isPresent(),
                    "Profile for category " + cat + " should exist");
        }

        // Test idempotency: re-running seeder should not increase profile count
        seeder.seedProfilesIfMissing();
        assertEquals(5, profileRepo.findByActiveTrue().size());
    }

    @Test
    void testAllSevenTablesAreOperational() {
        assertNotNull(profileRepo.count());
        assertNotNull(checkpointRepo.count());
        assertNotNull(metricRepo.count());
        assertNotNull(assessmentRepo.count());
        assertNotNull(checkpointResultRepo.count());
        assertNotNull(metricResultRepo.count());
        assertNotNull(recommendationRepo.count());

        assertTrue(metricRepo.count() > 0, "Seeded metrics should be present");
        assertTrue(recommendationRepo.count() > 0, "Seeded recommendation rules should be present");
    }

    @Test
    void testGetFrameworksEndpointReturnsFiveProfiles() throws Exception {
        var result = mockMvc.perform(get("/governance/frameworks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[*].category", containsInAnyOrder(
                        "TRADITIONAL_ML", "DEEP_LEARNING", "LLM", "GENERATIVE_AI", "OTHER")))
                .andExpect(jsonPath("$[?(@.category=='TRADITIONAL_ML')].checkpoints[*].metrics[*].metricId",
                        hasItems("file_integrity", "model_loads", "latency_p99_ms", "accuracy", "f1_score", "fairness_gap")))
                .andExpect(jsonPath("$[?(@.category=='GENERATIVE_AI')].checkpoints[*].metrics[*].metricId",
                        hasItems("file_integrity", "model_loads", "latency_p99_ms", "fid_score", "safety_flag_rate")))
                .andExpect(jsonPath("$[?(@.category=='OTHER')].checkpoints[*].metrics[*].metricId",
                        hasItems("file_integrity", "model_loads", "custom_metric")))
                .andReturn();
        System.out.println("FRAMEWORKS_JSON_OUTPUT_START");
        System.out.println(result.getResponse().getContentAsString());
        System.out.println("FRAMEWORKS_JSON_OUTPUT_END");
    }
}
