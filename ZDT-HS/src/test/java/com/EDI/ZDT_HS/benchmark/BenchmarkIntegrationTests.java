package com.EDI.ZDT_HS.benchmark;

import com.EDI.ZDT_HS.governance.AuditVerifier;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
class BenchmarkIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private NaiveVersionManager versionManager;

    @Autowired
    private AuditVerifier auditVerifier;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void benchmarkPageServed() throws Exception {
        mockMvc.perform(get("/benchmark.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Before vs After ZDT-HS")));
    }

    @Test
    void fullBeforeVsAfterBenchmarkPipelineAndPersistence() throws Exception {
        String preBenchmarkActiveId = versionManager.getCurrentVersionId();

        String payload = """
                {
                  "repetitions": 3,
                  "durationMs": 3000,
                  "concurrency": 4,
                  "swapCount": 4,
                  "clientTimeoutMs": 20,
                  "warmupRequests": 30,
                  "runInt8FallbackProbe": true
                }
                """;

        MvcResult runResult = mockMvc.perform(post("/api/benchmark/run?async=false")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();

        String json = runResult.getResponse().getContentAsString();
        JsonNode root = objectMapper.readTree(json);

        String runId = root.path("runId").asText();
        assertFalse(runId.isBlank(), "runId must be returned");

        // Verify 3 before & 3 after repetitions with actual swaps and valid predictions
        JsonNode beforeReps = root.path("beforeRepetitions");
        JsonNode afterReps = root.path("afterRepetitions");
        assertEquals(3, beforeReps.size(), "Expected 3 Phase 1 repetitions");
        assertEquals(3, afterReps.size(), "Expected 3 Phase 2 repetitions");

        for (int i = 0; i < 3; i++) {
            JsonNode b = beforeReps.get(i);
            assertEquals("BEFORE", b.path("phase").asText());
            assertEquals(4, b.path("swapsExecuted").asInt(), "Phase 1 must execute 4 swaps");
            assertTrue(b.path("totalRequests").asLong() > 0, "Phase 1 must serve requests");
            assertTrue(b.path("validPredictions").asLong() > 0, "Phase 1 must produce valid liquidity predictions");
            assertTrue(b.path("predictionIntegrityOk").asBoolean(), "Phase 1 prediction integrity must hold");

            JsonNode a = afterReps.get(i);
            assertEquals("AFTER", a.path("phase").asText());
            assertEquals(4, a.path("swapsExecuted").asInt(), "Phase 2 must execute 4 ZDT-HS swaps");
            assertTrue(a.path("totalRequests").asLong() > 0, "Phase 2 must serve requests");
            assertEquals(a.path("successfulRequests").asLong(), a.path("validPredictions").asLong(),
                    "Every successful Phase 2 request must yield valid liquidity logits");
            assertEquals(0L, a.path("failedRequests").asLong(), "Phase 2 should have 0 failed requests");
            assertEquals(0L, a.path("interruptedRequests").asLong(), "Phase 2 should have 0 interrupted requests");
            assertTrue(a.path("predictionIntegrityOk").asBoolean(), "Phase 2 prediction integrity must hold");
            assertTrue(a.path("auditChainValid").asBoolean(), "Audit chain must remain valid during Phase 2");
            assertFalse(a.path("avgGateEvalMs").isNull());
            assertFalse(a.path("avgPredictiveAdmissionMs").isNull());
            assertFalse(a.path("avgRetirementDurationMs").isNull());
            assertFalse(a.path("fallbackTransitionMs").isNull());
        }

        // Comparison table populated cleanly
        JsonNode table = root.path("comparisonTable");
        assertTrue(table.size() >= 13, "Comparison table should cover all required metrics");

        // No temporary benchmark version left active & global audit chain valid
        String activeAfter = versionManager.getCurrentVersionId();
        assertNotNull(activeAfter);
        assertFalse(activeAfter.startsWith("b-"), "Must restore a base model, not leave temporary benchmark id: " + activeAfter);
        var verifyResult = auditVerifier.verify();
        assertTrue(verifyResult.ok(),
                "SHA-256 audit chain must remain valid after benchmark: " + verifyResult.message() + " (seq=" + verifyResult.lastSeq() + ")");

        // Verify persisted files exist on disk
        Path runDir = Paths.get("benchmark-results", runId);
        assertTrue(Files.exists(runDir.resolve("benchmark-report.json")), "benchmark-report.json must exist");
        assertTrue(Files.exists(runDir.resolve("benchmark-comparison.csv")), "benchmark-comparison.csv must exist");
        assertTrue(Files.exists(runDir.resolve("benchmark-raw-repetitions.csv")), "benchmark-raw-repetitions.csv must exist");
        assertTrue(Files.exists(runDir.resolve("benchmark-report.md")), "benchmark-report.md must exist");

        // Verify read endpoints
        mockMvc.perform(get("/api/benchmark/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.running", is(false)))
                .andExpect(jsonPath("$.latestRunId", is(runId)));

        mockMvc.perform(get("/api/benchmark/latest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId", is(runId)));

        mockMvc.perform(get("/api/benchmark/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].runId", notNullValue()));

        mockMvc.perform(get("/api/benchmark/runs/" + runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runId", is(runId)));

        mockMvc.perform(get("/api/benchmark/runs/" + runId + "/csv"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("text/csv")))
                .andExpect(content().string(containsString("metricKey,metricName")));

        // Verify existing Liquidity Gap Detector endpoints still function cleanly after benchmark
        mockMvc.perform(post("/api/liquidity/detect")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sequential\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.decision", anyOf(is("GAP"), is("NO GAP"))))
                .andExpect(jsonPath("$.ai_probability", greaterThanOrEqualTo(0.0)));

        mockMvc.perform(get("/api/liquidity/compare?ingestNew=false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.comparisons.tcn.probability", greaterThanOrEqualTo(0.0)));
    }
}
