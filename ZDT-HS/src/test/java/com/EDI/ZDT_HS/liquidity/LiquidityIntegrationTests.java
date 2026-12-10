package com.EDI.ZDT_HS.liquidity;

import com.EDI.ZDT_HS.domain.GovernanceStatus;
import com.EDI.ZDT_HS.governance.AuditVerifier;
import com.EDI.ZDT_HS.governance.GovernanceService;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
class LiquidityIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private NaiveVersionManager versionManager;

    @Autowired
    private GovernanceService governanceService;

    @Autowired
    private AuditVerifier auditVerifier;

    @Autowired
    private ModelChangeEventRepository changeRepo;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void allFourLiquidityModelsLoadedAndGoverned() {
        Set<String> loaded = versionManager.getLoadedVersionIds();
        for (String id : List.of("liquidity-rnn", "liquidity-lstm", "liquidity-hybrid", "liquidity-tcn")) {
            assertTrue(loaded.contains(id), "Expected loaded version: " + id);
            assertEquals(GovernanceStatus.APPROVED, governanceService.get(id).getStatus());
        }
        // Existing ZDT-HS current version remains active
        assertNotNull(versionManager.getCurrentVersionId());
    }

    @Test
    void compareAllFourModelsReturnsValidPredictions() throws Exception {
        mockMvc.perform(get("/api/liquidity/compare"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.comparisons.rnn.probability", allOf(greaterThanOrEqualTo(0.0), lessThanOrEqualTo(1.0))))
                .andExpect(jsonPath("$.comparisons.lstm.probability", allOf(greaterThanOrEqualTo(0.0), lessThanOrEqualTo(1.0))))
                .andExpect(jsonPath("$.comparisons.hybrid.probability", allOf(greaterThanOrEqualTo(0.0), lessThanOrEqualTo(1.0))))
                .andExpect(jsonPath("$.comparisons.tcn.probability", allOf(greaterThanOrEqualTo(0.0), lessThanOrEqualTo(1.0))));
    }

    @Test
    void endToEndDetectionChangeTrackingHotSwapAndAssessment() throws Exception {
        // 1. Warm up buffer with normal ticks
        for (int i = 0; i < 16; i++) {
            mockMvc.perform(post("/api/liquidity/detect")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"sequential\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));
        }

        // 2. Inject spread spike scenario to trigger rule/gap change detection
        mockMvc.perform(post("/api/liquidity/detect")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"SPREAD_SPIKE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("GAP"))
                .andExpect(jsonPath("$.rule_based.triggered").value(true));

        // 3. Config change (pin model + adjust threshold)
        mockMvc.perform(post("/api/liquidity/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"routingMode\":\"PINNED\",\"pinnedModel\":\"lstm\",\"actor\":\"test-runner\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routingMode").value("PINNED"))
                .andExpect(jsonPath("$.pinnedModel").value("lstm"));

        // Restore AUTO routing
        mockMvc.perform(post("/api/liquidity/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"routingMode\":\"AUTO\",\"actor\":\"test-runner\"}"))
                .andExpect(status().isOk());

        // 4. Zero-downtime hot-swap on liquidity-tcn slot
        mockMvc.perform(post("/api/liquidity/hotswap")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"modelType\":\"tcn\",\"actor\":\"test-runner\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.versionId").value("liquidity-tcn"));

        // 5. Run ZDT-HS Assessment on liquidity-tcn
        mockMvc.perform(post("/api/liquidity/assess/tcn?actor=test-runner"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionId").value("liquidity-tcn"))
                .andExpect(jsonPath("$.overallStatus").isNotEmpty());

        // 6. Verify unified monitor state + persisted changes + audit chain integrity
        mockMvc.perform(get("/api/liquidity/monitor/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.models", hasSize(4)))
                .andExpect(jsonPath("$.recentDetections", hasSize(greaterThanOrEqualTo(10))))
                .andExpect(jsonPath("$.recentChanges", hasSize(greaterThanOrEqualTo(2))))
                .andExpect(jsonPath("$.auditChain.ok").value(true));

        List<ModelChangeEventEntity> hotSwaps = changeRepo.findTop100ByCategoryOrderByDetectedAtDesc("HOT_SWAP");
        assertFalse(hotSwaps.isEmpty(), "Expected HOT_SWAP change event recorded");

        assertTrue(auditVerifier.verify().ok(), "Audit chain must remain valid");
    }

    @Test
    void unifiedAndLegacyDashboardsAreServed() throws Exception {
        mockMvc.perform(get("/index.html")).andExpect(status().isOk());
        mockMvc.perform(get("/dashboard.html")).andExpect(status().isOk());
        mockMvc.perform(get("/assessment.html")).andExpect(status().isOk());
    }
}
