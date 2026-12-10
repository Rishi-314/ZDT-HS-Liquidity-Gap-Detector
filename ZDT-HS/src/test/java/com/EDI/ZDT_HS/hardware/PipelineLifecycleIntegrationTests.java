package com.EDI.ZDT_HS.hardware;

import com.EDI.ZDT_HS.assessment.controller.AssessmentController;
import com.EDI.ZDT_HS.assessment.domain.ModelCategory;
import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.domain.GovernanceStatus;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.governance.AuditVerifier;
import com.EDI.ZDT_HS.governance.GovernanceService;
import com.EDI.ZDT_HS.governance.SwapDeniedException;
import com.EDI.ZDT_HS.inference.InferenceService;
import com.EDI.ZDT_HS.inference.ModelRetiredException;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.liquidity.LiquidityMonitorService;
import com.EDI.ZDT_HS.repository.AuditEventRepository;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import com.EDI.ZDT_HS.service.ModelHistoryService;
import com.sun.net.httpserver.HttpServer;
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

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
class PipelineLifecycleIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private HardwareMonitoringService hardwareService;

    @Autowired
    private SelfHealingService selfHealingService;

    @Autowired
    private NaiveVersionManager versionManager;

    @Autowired
    private GovernanceService governanceService;

    @Autowired
    private InferenceService inferenceService;

    @Autowired
    private LiquidityMonitorService liquidityService;

    @Autowired
    private AuditVerifier auditVerifier;

    @Autowired
    private AuditEventRepository auditRepo;

    @Autowired
    private GovernedVersionRepository governedRepo;

    @Autowired
    private ModelHistoryService historyService;

    @Autowired
    private ZdtConfig zdtConfig;

    @Autowired
    private ObjectMapper mapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        hardwareService.setTestAvailableRamBytesOverride(null);
        hardwareService.setTestClockOverride(null, null);
        hardwareService.setTestLhmUrlOverride(null);
    }

    @AfterEach
    void cleanup() {
        hardwareService.setTestAvailableRamBytesOverride(null);
        hardwareService.setTestClockOverride(null, null);
        hardwareService.setTestLhmUrlOverride(null);
        liquidityService.setThermalFallback(false, null, "test cleanup");
    }

    private static String lhmPayload(double tempC, double clockMhz, double maxClockMhz) {
        return String.format(java.util.Locale.US, """
                {
                  "Text": "Sensor",
                  "Children": [{
                    "Text": "Intel Core i7-13700H",
                    "ImageURL": "images_icon/cpu.png",
                    "Children": [
                      {
                        "Text": "Temperatures",
                        "Children": [
                          { "Text": "CPU Package", "Value": "%.1f °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/10" }
                        ]
                      },
                      {
                        "Text": "Clocks",
                        "Children": [
                          { "Text": "CPU Core #1", "Value": "%.1f MHz", "Max": "%.1f MHz", "Type": "Clock", "SensorId": "/intelcpu/0/clock/1" }
                        ]
                      }
                    ]
                  }]
                }
                """, tempC, clockMhz, maxClockMhz);
    }

    @Test
    void softwareOnboardingDetectsShaTamperingDuringValidation() throws Exception {
        String verId = "tamper-test-" + System.currentTimeMillis();
        Path tempModel = Files.createTempFile("zdt-tamper-", ".onnx");
        Files.copy(Paths.get("src/main/resources/models/model-v1.onnx"), tempModel, StandardCopyOption.REPLACE_EXISTING);

        try {
            GovernedVersionEntity reg = governanceService.register(verId, tempModel.toString(), "alice", "tamper check");
            assertEquals(GovernanceStatus.REGISTERED, reg.getStatus());
            assertNotNull(reg.getSha256());

            // Corrupt/tamper with the model file on disk after registration
            byte[] original = Files.readAllBytes(tempModel);
            original[original.length - 1] ^= (byte) 0xFF;
            Files.write(tempModel, original);

            GovernedVersionEntity validated = governanceService.validate(verId, "alice");
            assertEquals(GovernanceStatus.VALIDATION_FAILED, validated.getStatus());
            assertEquals("FAILED", validated.getValidationStatus());
            assertTrue(validated.getValidationReport().contains("SHA-256 integrity mismatch"));

            // Ensure tampered version cannot be swapped to
            assertThrows(SwapDeniedException.class, () -> versionManager.swapTo(verId));
        } finally {
            governedRepo.findById(verId).ifPresent(governedRepo::delete);
            Files.deleteIfExists(tempModel);
        }
    }

    @Test
    void threeGateCheckEnforcedServerSideIncludingThermalPredictiveAndRamSafety() throws Exception {
        String candId = "three-gate-" + System.currentTimeMillis();
        String modelPath = "src/main/resources/models/model-v3.onnx";

        // 1. Register + Validate + Two-person Approve + Assess
        governanceService.register(candId, modelPath, "alice", "three-gate test");
        GovernedVersionEntity val = governanceService.validate(candId, "alice");
        assertEquals(GovernanceStatus.VALIDATED, val.getStatus());
        assertTrue(val.getValidationReport().contains("\"sha256Verified\":true"));
        assertTrue(val.getValidationReport().contains("\"dryRunVerified\":true"));

        // Self-approval blocked
        assertThrows(IllegalStateException.class, () -> governanceService.approve(candId, "alice", "self"));
        governanceService.approve(candId, "bob", "approved by bob");

        // Start & evaluate OTHER assessment (all critical computed metrics pass -> score 100%)
        String startResp = mockMvc.perform(post("/governance/assessments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new AssessmentController.StartAssessmentRequest(
                                candId, ModelCategory.OTHER, null, "bob"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String asmId = mapper.readTree(startResp).path("assessmentId").asText();
        mockMvc.perform(post("/governance/assessments/" + asmId + "/evaluate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complianceScore").value(100.0));

        // 2. Spin up loopback LHM server serving 82.0°C -> Gate 3 must DENY swap via HTTP 409!
        AtomicReference<String> jsonRef = new AtomicReference<>(lhmPayload(82.0, 3500.0, 4000.0));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/data.json", ex -> {
            byte[] b = jsonRef.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        boolean prevHealing = zdtConfig.getHardware().isSelfHealingEnabled();
        try {
            zdtConfig.getHardware().setSelfHealingEnabled(false); // isolate Gate 3 test
            hardwareService.setTestLhmUrlOverride("http://127.0.0.1:" + server.getAddress().getPort() + "/data.json");

            // Wait for 500ms LHM probe to pick up 82.0°C
            long deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                hardwareService.sampleOnce();
                var eval = hardwareService.evaluateSwapAdmission(candId, false);
                if (eval.cpuTempC() != null && eval.cpuTempC() >= 80.0) break;
                Thread.sleep(100);
            }

            // Verify HTTP 409 SwapDeniedException from Gate 3 (Thermal >= 80°C)
            MvcResult deniedRes = mockMvc.perform(post("/admin/models/swap").param("versionId", candId))
                    .andExpect(status().isConflict())
                    .andReturn();
            JsonNode errNode = mapper.readTree(deniedRes.getResponse().getContentAsString());
            assertEquals("swap_denied", errNode.path("error").asText());
            assertTrue(errNode.path("reason").asText().contains("80.0"));

            // Verify Gate diagnostics endpoint reflects Gate 1 PASS, Gate 2 PASS, Gate 3 DENIED
            mockMvc.perform(get("/admin/models/gates").param("versionId", candId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.gate1Governance.passed").value(true))
                    .andExpect(jsonPath("$.gate2Quality.passed").value(true))
                    .andExpect(jsonPath("$.gate3Hardware.passed").value(false))
                    .andExpect(jsonPath("$.allGatesPassed").value(false));

            // 3. Cool to 62°C, but simulate insufficient RAM -> Gate 3 must DENY for RAM!
            jsonRef.set(lhmPayload(62.0, 3500.0, 4000.0));
            hardwareService.setTestAvailableRamBytesOverride(1024L * 1024L); // 1 MB free
            Thread.sleep(600);
            hardwareService.sampleOnce();

            MvcResult ramDenied = mockMvc.perform(post("/admin/models/swap").param("versionId", candId))
                    .andExpect(status().isConflict())
                    .andReturn();
            assertTrue(ramDenied.getResponse().getContentAsString().contains("Insufficient RAM"));

            // 4. Restore normal RAM -> All 3 gates pass -> Swap succeeds!
            hardwareService.setTestAvailableRamBytesOverride(null);
            hardwareService.sampleOnce();
            mockMvc.perform(post("/admin/models/swap").param("versionId", candId))
                    .andExpect(status().isOk());
            assertEquals(candId, versionManager.getCurrentVersionId());

            // Swap back to v2 and retire candId
            versionManager.ensureLoaded("v2", "src/main/resources/models/model-v2.onnx");
            mockMvc.perform(post("/admin/models/swap").param("versionId", "v2"))
                    .andExpect(status().isOk());
            assertTrue(auditVerifier.verify().ok(), "Audit chain must remain intact after gate denials and swaps");
        } finally {
            zdtConfig.getHardware().setSelfHealingEnabled(prevHealing);
            hardwareService.setTestLhmUrlOverride(null);
            server.stop(0);
            governedRepo.findById(candId).ifPresent(governedRepo::delete);
        }
    }

    @Test
    void autonomousSelfHealingInt8FallbackHysteresisAndFp32Restoration() throws Exception {
        AtomicReference<String> jsonRef = new AtomicReference<>(lhmPayload(64.0, 3600.0, 4000.0));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/data.json", ex -> {
            byte[] b = jsonRef.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        long prevCooldown = zdtConfig.getHardware().getHealingCooldownMs();

        try {
            zdtConfig.getHardware().setHealingCooldownMs(0L);
            hardwareService.setTestLhmUrlOverride("http://127.0.0.1:" + server.getAddress().getPort() + "/data.json");
            // Wait for 500ms LHM background poller to ingest the 64.0°C mock baseline before initializing v2
            long baselineDeadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < baselineDeadline) {
                hardwareService.sampleOnce();
                var eval = hardwareService.evaluateSwapAdmission("v2", false);
                if (eval.cpuTempC() != null && eval.cpuTempC() < 70.0 && eval.allowed()) {
                    break;
                }
                Thread.sleep(100);
            }

            // Ensure FP32 v2 is active initially
            versionManager.ensureLoaded("v2", "src/main/resources/models/model-v2.onnx");
            versionManager.swapTo("v2");
            assertEquals("v2", versionManager.getCurrentVersionId());

            // 1. Overheat to 79.0°C (>= 78°C self-healing threshold) -> triggers INT8 fallback!
            jsonRef.set(lhmPayload(79.0, 3200.0, 4000.0));
            long deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                hardwareService.sampleOnce();
                if ("v1-int8".equals(versionManager.getCurrentVersionId())) break;
                Thread.sleep(100);
            }
            assertEquals("v1-int8", versionManager.getCurrentVersionId(), "Must switch to INT8 fallback at >= 78°C");
            assertTrue(liquidityService.isThermalFallbackActive(), "Liquidity detector must engage INT8 fallback");

            // Inference continues seamlessly on INT8 fallback AND Liquidity detection routes through INT8!
            float[] input = new float[784];
            float[] out = inferenceService.infer(input, new long[]{1, 1, 28, 28});
            assertEquals(10, out.length);

            Map<String, Object> liqRes = liquidityService.detect(0, true, null, null, null, null, null);
            assertEquals("liquidity-tcn-int8", liqRes.get("version_id"));
            assertEquals(Boolean.TRUE, liqRes.get("int8_fallback"));

            // 2. Cool to 72.0°C (inside 68°C–78°C hysteresis band) -> MUST stay in INT8 fallback!
            jsonRef.set(lhmPayload(72.0, 3400.0, 4000.0));
            Thread.sleep(650);
            hardwareService.sampleOnce();
            assertEquals("v1-int8", versionManager.getCurrentVersionId(), "Must hold INT8 in 68-78°C hysteresis band");

            // 3. Cool to 65.0°C (< 68°C restoration threshold) -> MUST restore FP32 v2 automatically!
            jsonRef.set(lhmPayload(65.0, 3800.0, 4000.0));
            deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                hardwareService.sampleOnce();
                if ("v2".equals(versionManager.getCurrentVersionId())) break;
                Thread.sleep(100);
            }
            assertEquals("v2", versionManager.getCurrentVersionId(), "Must restore FP32 v2 below 68°C");
            assertFalse(liquidityService.isThermalFallbackActive(), "Liquidity detector must restore FP32 routing");

            // Verify self-healing API & audit chain
            mockMvc.perform(get("/api/hardware/self-healing"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.fallbackActive").value(false))
                    .andExpect(jsonPath("$.history", hasSize(greaterThanOrEqualTo(2))));
            assertTrue(auditVerifier.verify().ok(), "Audit chain must verify after self-healing cycle");
        } finally {
            zdtConfig.getHardware().setHealingCooldownMs(prevCooldown);
            hardwareService.setTestLhmUrlOverride(null);
            server.stop(0);
        }
    }

    @Test
    void concurrentInferenceDuringSwapAndAdaptiveWatchdogQuarantine() throws Exception {
        // 1. Verify adaptive watchdog scales drain deadline by CPU clock ratio
        long baseDrain = zdtConfig.getModel().getDrainDeadlineMs();
        hardwareService.setTestClockOverride(2000.0, 4000.0); // 0.5x throttled
        assertEquals(0.5, hardwareService.getCurrentClockRatio(), 0.001);
        assertEquals(Math.min(zdtConfig.getHardware().getMaxDrainDeadlineMs(), baseDrain * 2),
                versionManager.getEffectiveDrainDeadlineMs());

        hardwareService.setTestClockOverride(null, null);
        double liveRatio = hardwareService.getCurrentClockRatio();
        assertTrue(liveRatio >= 0.25 && liveRatio <= 1.5, "Live clock ratio must stay within bounds: " + liveRatio);

        // 2. Concurrent fast inferences during hot-swap complete without native errors
        versionManager.ensureLoaded("v1", "src/main/resources/models/model-v1.onnx");
        versionManager.ensureLoaded("v2", "src/main/resources/models/model-v2.onnx");
        versionManager.swapTo("v1");

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> futures = new ArrayList<>();
        float[] input = new float[784];
        for (int i = 0; i < 20; i++) {
            futures.add(pool.submit(() -> {
                float[] res = inferenceService.infer(input, new long[]{1, 1, 28, 28});
                return res.length;
            }));
        }
        versionManager.ensureLoaded("v2", "src/main/resources/models/model-v2.onnx");
        versionManager.swapTo("v2");
        for (Future<Integer> f : futures) {
            assertEquals(10, f.get(5, TimeUnit.SECONDS));
        }
        pool.shutdown();

        // 2b. Mid-flight cooperative cancellation on /infer/slow returns 503 retry-safe ModelRetiredException
        versionManager.ensureLoaded("v1", "src/main/resources/models/model-v1.onnx");
        ExecutorService slowExec = Executors.newSingleThreadExecutor();
        Future<Throwable> slowFuture = slowExec.submit(() -> {
            try {
                inferenceService.infer(input, new long[]{1, 1, 28, 28}, 8000L);
                return null;
            } catch (Throwable t) {
                return t;
            }
        });
        Thread.sleep(250);
        versionManager.swapTo("v1");
        Throwable slowErr = slowFuture.get(5, TimeUnit.SECONDS);
        assertInstanceOf(ModelRetiredException.class, slowErr,
                "Slow request during swap must cooperatively abort with ModelRetiredException");
        slowExec.shutdown();
        versionManager.ensureLoaded("v2", "src/main/resources/models/model-v2.onnx");
        versionManager.swapTo("v2");

        // 3. Cooperative retirement + timeout quarantine when slow/pinned request exceeds adaptive deadline
        String slowVer = "quarantine-test-" + System.currentTimeMillis();
        versionManager.loadVersion(slowVer, "src/main/resources/models/model-v1.onnx");
        ModelVersion mv = versionManager.getLoadedVersions().stream()
                .filter(v -> v.getVersionId().equals(slowVer))
                .findFirst().orElseThrow();

        // Pin a lease to simulate an in-flight request that outlasts drain deadline
        ModelVersion.Lease pinnedLease = mv.acquire();
        long prevDeadline = zdtConfig.getModel().getDrainDeadlineMs();
        long prevMinDeadline = zdtConfig.getHardware().getMinDrainDeadlineMs();
        try {
            zdtConfig.getModel().setDrainDeadlineMs(250L);
            zdtConfig.getHardware().setMinDrainDeadlineMs(250L);

            versionManager.retireVersion(slowVer);
            assertEquals(ModelVersion.State.TERMINATING, mv.getState());
            // New acquires are strictly blocked during retirement
            assertThrows(IllegalStateException.class, mv::acquire);

            Thread.sleep(450);
            versionManager.sweep();
            assertEquals(ModelVersion.State.QUARANTINED, mv.getState());

            // Give async history-writer a moment to persist QUARANTINED state
            Thread.sleep(200);
            boolean recordedQuarantined = historyService.recentVersions().stream()
                    .anyMatch(e -> slowVer.equals(e.getVersionId()) && "QUARANTINED".equals(e.getFinalState()));
            assertTrue(recordedQuarantined, "ModelHistoryService must record QUARANTINED finalState");
            assertTrue(auditVerifier.verify().ok(), "Audit chain must remain valid after quarantine");
        } finally {
            pinnedLease.release();
            zdtConfig.getModel().setDrainDeadlineMs(prevDeadline);
            zdtConfig.getHardware().setMinDrainDeadlineMs(prevMinDeadline);
        }
    }

    @Test
    void allDashboardsAndTelemetryEndpointsServeValidResponses() throws Exception {
        for (String page : List.of("/", "/index.html", "/dashboard.html", "/models.html",
                "/assessment.html", "/audit.html", "/hardware.html")) {
            mockMvc.perform(get(page)).andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/dashboard/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectiveDrainDeadlineMs").isNumber())
                .andExpect(jsonPath("$.selfHealing").exists());
        mockMvc.perform(get("/api/hardware/metrics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.safety.thresholds.normalAdmissionMaxTempC").value(80.0))
                .andExpect(jsonPath("$.safety.thresholds.selfHealingTriggerTempC").value(78.0))
                .andExpect(jsonPath("$.safety.thresholds.restoreFp32BelowTempC").value(68.0))
                .andExpect(jsonPath("$.safety.int8ModelAvailable").value(true));
        mockMvc.perform(get("/admin/models/gates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(2))));
    }
}
