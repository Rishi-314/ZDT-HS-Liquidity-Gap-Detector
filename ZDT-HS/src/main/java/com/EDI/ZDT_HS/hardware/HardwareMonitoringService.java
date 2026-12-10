package com.EDI.ZDT_HS.hardware;

import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class HardwareMonitoringService {

    private static final Logger log = LoggerFactory.getLogger(HardwareMonitoringService.class);

    public static final int SAMPLE_INTERVAL_MS = 500;
    public static final int HISTORY_CAPACITY = 120; // 120 samples * 500 ms = 60 seconds
    private static final int TEMP_WINDOW_CAPACITY = 12;

    public static final int DEFAULT_LHM_PORT = 8085;
    public static final String LHM_ENDPOINT = "http://127.0.0.1:" + DEFAULT_LHM_PORT + "/data.json";
    private static final long LHM_STALE_THRESHOLD_MS = 2500L;

    public static final double NORMAL_ADMISSION_MAX_TEMP_C = 80.0;
    public static final double SELF_HEALING_TRIGGER_TEMP_C = 78.0;
    public static final double RESTORE_FP32_BELOW_TEMP_C = 68.0;

    private static final Pattern TEMP_NUMBER_PATTERN = Pattern.compile("(-?\\d+(?:[.,]\\d+)?)");

    public record LhmDiscovery(
            Boolean processRunning,
            Integer listeningPort,
            Integer configuredPort,
            Boolean webServerEnabled,
            String configPath
    ) {
        public static LhmDiscovery unknown() {
            return new LhmDiscovery(null, null, null, null, null);
        }
    }

    public record CoreTempReading(String label, double tempC, String sensorId) {}

    public record CpuSensorReading(String name, String type, Double value, String unit,
                                   String rawValue, String min, String max, String sensorId) {}

    public record LhmTempResult(
            boolean providerOnline,
            String providerStatus,
            Double cpuTempC,
            String sensorLabel,
            String sourceDescription,
            String activeUrl,
            Integer activePort,
            String errorMessage,
            long fetchedAtMs,
            Double cpuPackageTempC,
            Double coreAverageTempC,
            List<CoreTempReading> cpuCoreTemps,
            Double lhmCpuClockMhz,
            Double lhmCpuMaxClockMhz,
            Double cpuLoadPct,
            Double cpuPackagePowerW,
            Double cpuCoreVoltageV,
            List<CpuSensorReading> otherCpuSensors
    ) {
        public LhmTempResult(
                boolean providerOnline, String providerStatus, Double cpuTempC,
                String sensorLabel, String sourceDescription, String activeUrl,
                Integer activePort, String errorMessage, long fetchedAtMs) {
            this(providerOnline, providerStatus, cpuTempC, sensorLabel, sourceDescription,
                    activeUrl, activePort, errorMessage, fetchedAtMs,
                    null, null, List.of(), null, null, null, null, null, List.of());
        }

        public static LhmTempResult offline(String status, String activeUrl, Integer activePort, String error, long nowMs) {
            return new LhmTempResult(
                    false, status, null, null, "Sensor Provider Offline",
                    activeUrl, activePort, error, nowMs,
                    null, null, List.of(), null, null, null, null, null, List.of()
            );
        }
    }

    public record RawSensorReading(
            Double cpuTempC,
            String tempSource,
            boolean tempProviderOnline,
            String tempProviderStatus,
            String tempProviderUrl,
            Integer tempConfiguredPort,
            Boolean lhmProcessRunning,
            Boolean lhmWebServerEnabled,
            Integer lhmListeningPort,
            String tempSensorLabel,
            String tempError,
            Double cpuClockMhz,
            Double cpuMaxClockMhz,
            String clockSource,
            Double pageFaultRatePerSec,
            String pageFaultSource,
            Long processWorkingSetBytes,
            Double cpuPackageTempC,
            Double coreAverageTempC,
            List<CoreTempReading> cpuCoreTemps,
            Double cpuLoadPct,
            Double cpuPackagePowerW,
            Double cpuCoreVoltageV,
            List<CpuSensorReading> otherCpuSensors
    ) {
        public RawSensorReading(
                Double cpuTempC, String tempSource, boolean tempProviderOnline, String tempProviderStatus,
                String tempProviderUrl, Integer tempConfiguredPort, Boolean lhmProcessRunning,
                Boolean lhmWebServerEnabled, Integer lhmListeningPort, String tempSensorLabel,
                String tempError, Double cpuClockMhz, Double cpuMaxClockMhz, String clockSource,
                Double pageFaultRatePerSec, String pageFaultSource, Long processWorkingSetBytes) {
            this(cpuTempC, tempSource, tempProviderOnline, tempProviderStatus, tempProviderUrl,
                    tempConfiguredPort, lhmProcessRunning, lhmWebServerEnabled, lhmListeningPort,
                    tempSensorLabel, tempError, cpuClockMhz, cpuMaxClockMhz, clockSource,
                    pageFaultRatePerSec, pageFaultSource, processWorkingSetBytes,
                    null, null, List.of(), null, null, null, List.of());
        }
    }

    public record HistoryPoint(
            long timestamp,
            Double cpuTempC,
            Double heatingRateCPerSec,
            Double cpuClockMhz,
            Double availableRamMb,
            Double usedRamMb,
            Double ramUsedPct,
            Double pageFaultRatePerSec,
            Double predictedPostSwapPeakTempC
    ) {}

    public record SelfHealingStatusView(
            String selfHealingStatus,
            String recoveryStatus,
            boolean fallbackActive,
            String restoreTargetVersionId,
            String fallbackVersionId,
            String lastEventSummary,
            Long lastEventAtMs,
            String detailOverride
    ) {}

    public interface SelfHealingStatusProvider {
        SelfHealingStatusView currentStatus(Double cpuTempC, Boolean ramSufficient,
                                            Double predictedPeakTempC, boolean tempProviderOnline,
                                            boolean int8Available);
    }

    public record SwapAdmissionEvaluation(
            String targetVersionId,
            boolean allowed,
            String status,
            String reason,
            Double cpuTempC,
            Double heatingRateCPerSec,
            Double predictedPostSwapPeakTempC,
            double drainWindowSec,
            long effectiveDrainDeadlineMs,
            double cpuClockRatio,
            long activeModelFileBytes,
            long targetModelFileBytes,
            long estimatedDualSessionRamBytes,
            Long availableRamBytes,
            Long availableRamHeadroomBytes,
            Boolean ramSufficient,
            boolean tempProviderOnline,
            boolean selfHealingBypass
    ) {}

    private record TempSample(long timestampMs, double tempC) {}

    private final NaiveVersionManager versionManager;
    private final ZdtConfig zdtConfig;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final long pid = ProcessHandle.current().pid();
    private final boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private final boolean isLinux = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");

    private final Deque<TempSample> tempWindow = new ArrayDeque<>(TEMP_WINDOW_CAPACITY);
    private final Deque<HistoryPoint> historyBuffer = new ArrayDeque<>(HISTORY_CAPACITY);
    private final AtomicReference<Map<String, Object>> latestSnapshot = new AtomicReference<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<Consumer<Map<String, Object>>> telemetryListeners = new CopyOnWriteArrayList<>();

    private volatile SelfHealingStatusProvider selfHealingStatusProvider;
    private volatile Long testAvailableRamBytesOverride = null;
    private volatile Double testClockMhzOverride = null;
    private volatile Double testMaxClockMhzOverride = null;
    private volatile String testLhmUrlOverride = null;
    private volatile Double latestEffectiveClockMhz = null;
    private volatile Double latestEffectiveMaxClockMhz = null;

    private volatile LhmDiscovery latestLhmDiscovery = LhmDiscovery.unknown();
    private volatile LhmTempResult latestLhmReading = LhmTempResult.offline(
            "SENSOR_PROVIDER_OFFLINE", LHM_ENDPOINT, DEFAULT_LHM_PORT, "Initializing LibreHardwareMonitor probe...", 0L);
    private volatile Long lastSuccessfulSensorUpdateMs = null;
    private volatile RawSensorReading latestWindowsOtherSensors =
            new RawSensorReading(null, "Sensor Provider Offline", false, "SENSOR_PROVIDER_OFFLINE",
                    LHM_ENDPOINT, DEFAULT_LHM_PORT, null, null, null, null, null,
                    null, null, "Unavailable", null, "Unavailable", null);

    private volatile Double prevPageFaultRaw = null;
    private volatile Double prevPageFaultTs100Ns = null;
    private volatile Long prevLinuxPgFault = null;
    private volatile Long prevLinuxPgFaultNano = null;

    private volatile Process winProbeProcess;
    private Thread winProbeThread;
    private ScheduledExecutorService lhmPollExecutor;
    private ScheduledExecutorService samplerExecutor;

    @Autowired
    public HardwareMonitoringService(NaiveVersionManager versionManager, ZdtConfig zdtConfig, ObjectMapper objectMapper) {
        this.versionManager = versionManager;
        this.zdtConfig = zdtConfig;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(350))
                .build();
    }

    HardwareMonitoringService(NaiveVersionManager versionManager, ZdtConfig zdtConfig) {
        this(versionManager, zdtConfig, new ObjectMapper());
    }

    @PostConstruct
    void start() {
        running.set(true);

        if (isWindows) {
            winProbeThread = new Thread(this::runWindowsProbeLoop, "hardware-win-cim-probe");
            winProbeThread.setDaemon(true);
            winProbeThread.start();
        }

        lhmPollExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "hardware-lhm-http-probe");
            t.setDaemon(true);
            return t;
        });
        lhmPollExecutor.scheduleWithFixedDelay(this::pollLibreHardwareMonitor, 0, SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS);

        samplerExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "hardware-telemetry-sampler");
            t.setDaemon(true);
            return t;
        });
        sampleOnce();
        samplerExecutor.scheduleAtFixedRate(this::sampleOnce, SAMPLE_INTERVAL_MS, SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        running.set(false);
        if (samplerExecutor != null) {
            samplerExecutor.shutdownNow();
        }
        if (lhmPollExecutor != null) {
            lhmPollExecutor.shutdownNow();
        }
        Process p = winProbeProcess;
        if (p != null) {
            p.destroyForcibly();
        }
        if (winProbeThread != null) {
            winProbeThread.interrupt();
        }
    }

    public Map<String, Object> currentSnapshot(boolean includeHistory) {
        Map<String, Object> snap = latestSnapshot.get();
        if (snap == null) {
            snap = sampleOnce();
        }
        if (!includeHistory) {
            return snap;
        }
        Map<String, Object> withHistory = new LinkedHashMap<>(snap);
        withHistory.put("history", snapshotHistory());
        return withHistory;
    }

    public List<HistoryPoint> snapshotHistory() {
        synchronized (historyBuffer) {
            return new ArrayList<>(historyBuffer);
        }
    }

    public void setSelfHealingStatusProvider(SelfHealingStatusProvider provider) {
        this.selfHealingStatusProvider = provider;
    }

    public void addTelemetryListener(Consumer<Map<String, Object>> listener) {
        if (listener != null) telemetryListeners.addIfAbsent(listener);
    }

    public void removeTelemetryListener(Consumer<Map<String, Object>> listener) {
        telemetryListeners.remove(listener);
    }

    public void setTestAvailableRamBytesOverride(Long availableRamBytes) {
        this.testAvailableRamBytesOverride = availableRamBytes;
    }

    public void setTestClockOverride(Double clockMhz, Double maxClockMhz) {
        this.testClockMhzOverride = clockMhz;
        this.testMaxClockMhzOverride = maxClockMhz;
    }

    public void setTestLhmUrlOverride(String url) {
        this.testLhmUrlOverride = url;
    }

    public double getCurrentClockRatio() {
        Double cur = testClockMhzOverride != null ? testClockMhzOverride : latestEffectiveClockMhz;
        Double max = testMaxClockMhzOverride != null ? testMaxClockMhzOverride : latestEffectiveMaxClockMhz;
        if (cur == null || max == null || max <= 0.0 || cur <= 0.0) {
            return 1.0;
        }
        double raw = cur / max;
        return round4(Math.max(0.25, Math.min(1.5, raw)));
    }

    public long getEffectiveDrainDeadlineMs() {
        long base = zdtConfig.getModel() != null ? zdtConfig.getModel().getDrainDeadlineMs() : 5000L;
        long minMs = zdtConfig.getHardware() != null ? zdtConfig.getHardware().getMinDrainDeadlineMs() : 2000L;
        long maxMs = zdtConfig.getHardware() != null ? zdtConfig.getHardware().getMaxDrainDeadlineMs() : 20000L;
        double ratio = getCurrentClockRatio();
        long scaled = Math.round(base / ratio);
        return Math.max(minMs, Math.min(maxMs, scaled));
    }

    private void pollLibreHardwareMonitor() {
        if (!running.get()) return;
        long now = System.currentTimeMillis();
        LhmDiscovery disc = latestLhmDiscovery;

        List<String> candidateUrls = buildCandidateLhmUrls(disc);
        Integer primaryPort = disc.listeningPort() != null
                ? disc.listeningPort()
                : (disc.configuredPort() != null ? disc.configuredPort() : DEFAULT_LHM_PORT);
        String primaryUrl = candidateUrls.isEmpty() ? LHM_ENDPOINT : candidateUrls.get(0);

        String lastError = null;
        for (String url : candidateUrls) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofMillis(450))
                        .GET()
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    Integer port = extractPort(url, primaryPort);
                    LhmTempResult parsed = parseLibreHardwareMonitorJson(resp.body(), url, port, now);
                    if (parsed.providerOnline() && parsed.cpuTempC() != null) {
                        lastSuccessfulSensorUpdateMs = now;
                    }
                    latestLhmReading = parsed;
                    return;
                }
                lastError = "HTTP " + resp.statusCode() + " from " + url;
            } catch (Exception e) {
                String msg = e.getMessage();
                lastError = (msg != null && !msg.isBlank()) ? msg : ("Connection refused on " + url);
            }
        }

        String status = "SENSOR_PROVIDER_OFFLINE";
        String diagnostic = lastError != null ? lastError : ("Connection refused on " + primaryUrl);
        if (Boolean.FALSE.equals(disc.processRunning())) {
            status = "LHM_NOT_RUNNING";
            diagnostic = "LibreHardwareMonitor.exe is not running (connection refused on " + primaryUrl + ")";
        } else if (Boolean.TRUE.equals(disc.processRunning()) && Boolean.FALSE.equals(disc.webServerEnabled()) && disc.listeningPort() == null) {
            status = "WEBSERVER_DISABLED";
            diagnostic = "LibreHardwareMonitor is running, but Remote Web Server is disabled (port " + primaryPort + " not listening)";
        } else if (Boolean.TRUE.equals(disc.processRunning()) && disc.listeningPort() == null) {
            status = "WEBSERVER_DISABLED";
            diagnostic = "LibreHardwareMonitor is running, but no HTTP listener was detected on port " + primaryPort;
        }

        latestLhmReading = LhmTempResult.offline(status, primaryUrl, primaryPort, diagnostic, now);
    }

    List<String> buildCandidateLhmUrls(LhmDiscovery disc) {
        Set<String> urls = new LinkedHashSet<>();

        String overrideUrl = testLhmUrlOverride;
        if (overrideUrl == null || overrideUrl.isBlank()) {
            overrideUrl = System.getProperty("zdt.hardware.lhm-url");
        }
        if (overrideUrl == null || overrideUrl.isBlank()) {
            overrideUrl = System.getenv("ZDT_LHM_URL");
        }
        if ((overrideUrl == null || overrideUrl.isBlank()) && zdtConfig.getHardware() != null) {
            overrideUrl = zdtConfig.getHardware().getLhmUrl();
        }
        if (overrideUrl != null && !overrideUrl.isBlank()) {
            String trimmed = overrideUrl.trim();
            if (isLoopbackUrl(trimmed)) {
                urls.add(trimmed);
            }
        }

        if (disc != null && disc.listeningPort() != null && disc.listeningPort() > 0) {
            urls.add("http://127.0.0.1:" + disc.listeningPort() + "/data.json");
            urls.add("http://localhost:" + disc.listeningPort() + "/data.json");
        }
        if (disc != null && disc.configuredPort() != null && disc.configuredPort() > 0) {
            urls.add("http://127.0.0.1:" + disc.configuredPort() + "/data.json");
            urls.add("http://localhost:" + disc.configuredPort() + "/data.json");
        }

        urls.add("http://127.0.0.1:" + DEFAULT_LHM_PORT + "/data.json");
        urls.add("http://localhost:" + DEFAULT_LHM_PORT + "/data.json");
        return new ArrayList<>(urls);
    }

    private static boolean isLoopbackUrl(String raw) {
        try {
            URI u = URI.create(raw);
            String host = u.getHost();
            return host != null && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host));
        } catch (Exception e) {
            return false;
        }
    }

    private static Integer extractPort(String url, Integer fallback) {
        try {
            int p = URI.create(url).getPort();
            return p > 0 ? p : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    @SuppressWarnings("unchecked")
    LhmTempResult parseLibreHardwareMonitorJson(String json, String sourceUrl, Integer port, long nowMs) {
        if (json == null || json.isBlank()) {
            return LhmTempResult.offline("SENSOR_PROVIDER_OFFLINE", sourceUrl, port, "Empty response from " + sourceUrl, nowMs);
        }
        try {
            Map<String, Object> root = objectMapper.readValue(json, Map.class);
            LhmScanResult scan = new LhmScanResult();
            traverseLhmNode(root, false, "", scan);

            Double selectedTemp = null;
            String selectedLabel = null;
            Double computedCoreAvg = null;
            if (!scan.individualCoreTemps.isEmpty()) {
                double sum = 0.0;
                for (double t : scan.individualCoreTemps) sum += t;
                computedCoreAvg = round2(sum / scan.individualCoreTemps.size());
            }
            Double effectiveCoreAvg = scan.coreAverageTemp != null ? scan.coreAverageTemp : computedCoreAvg;

            if (scan.cpuPackageTemp != null) {
                selectedTemp = scan.cpuPackageTemp;
                selectedLabel = scan.cpuPackageLabel != null ? scan.cpuPackageLabel : "CPU Package";
            } else if (scan.coreAverageTemp != null) {
                selectedTemp = scan.coreAverageTemp;
                selectedLabel = scan.coreAverageLabel != null ? scan.coreAverageLabel : "Core Average";
            } else if (scan.tctlTdieTemp != null) {
                selectedTemp = scan.tctlTdieTemp;
                selectedLabel = scan.tctlTdieLabel != null ? scan.tctlTdieLabel : "Core (Tctl/Tdie)";
            } else if (scan.coreMaxTemp != null) {
                selectedTemp = scan.coreMaxTemp;
                selectedLabel = scan.coreMaxLabel != null ? scan.coreMaxLabel : "Core Max";
            } else if (computedCoreAvg != null) {
                selectedTemp = computedCoreAvg;
                selectedLabel = "Core Average (" + scan.individualCoreTemps.size() + " cores)";
            } else if (scan.genericCpuTemp != null) {
                selectedTemp = scan.genericCpuTemp;
                selectedLabel = scan.genericCpuLabel != null ? scan.genericCpuLabel : "CPU";
            }

            Double lhmClockMhz = null;
            if (!scan.coreClocksMhz.isEmpty()) {
                double sum = 0.0;
                for (double c : scan.coreClocksMhz) sum += c;
                lhmClockMhz = round1(sum / scan.coreClocksMhz.size());
            }

            if (selectedTemp == null) {
                return new LhmTempResult(
                        true,
                        "NO_CPU_SENSOR",
                        null,
                        null,
                        "LibreHardwareMonitor (No CPU Temp Sensor)",
                        sourceUrl,
                        port,
                        "Connected to " + sourceUrl + ", but no CPU Package or Core temperature sensor was exposed (ensure LibreHardwareMonitor runs as Administrator).",
                        nowMs,
                        null,
                        effectiveCoreAvg,
                        List.copyOf(scan.coreTempReadings),
                        lhmClockMhz,
                        scan.maxClockMhz,
                        scan.cpuLoadPct,
                        scan.cpuPackagePowerW,
                        scan.cpuCoreVoltageV,
                        List.copyOf(scan.otherCpuSensors)
                );
            }

            return new LhmTempResult(
                    true,
                    "ONLINE",
                    round2(selectedTemp),
                    selectedLabel,
                    "LibreHardwareMonitor (" + selectedLabel + ")",
                    sourceUrl,
                    port,
                    null,
                    nowMs,
                    scan.cpuPackageTemp != null ? round2(scan.cpuPackageTemp) : null,
                    effectiveCoreAvg,
                    List.copyOf(scan.coreTempReadings),
                    lhmClockMhz,
                    scan.maxClockMhz,
                    scan.cpuLoadPct,
                    scan.cpuPackagePowerW,
                    scan.cpuCoreVoltageV,
                    List.copyOf(scan.otherCpuSensors)
            );
        } catch (Exception e) {
            return LhmTempResult.offline("SENSOR_PROVIDER_OFFLINE", sourceUrl, port,
                    "Invalid JSON from " + sourceUrl + ": " + e.getMessage(), nowMs);
        }
    }

    LhmTempResult parseLibreHardwareMonitorJson(String json, long nowMs) {
        return parseLibreHardwareMonitorJson(json, LHM_ENDPOINT, DEFAULT_LHM_PORT, nowMs);
    }

    private static final class LhmScanResult {
        Double cpuPackageTemp;
        String cpuPackageLabel;
        Double coreAverageTemp;
        String coreAverageLabel;
        Double tctlTdieTemp;
        String tctlTdieLabel;
        Double coreMaxTemp;
        String coreMaxLabel;
        Double genericCpuTemp;
        String genericCpuLabel;
        final List<Double> individualCoreTemps = new ArrayList<>();
        final List<CoreTempReading> coreTempReadings = new ArrayList<>();
        final List<Double> coreClocksMhz = new ArrayList<>();
        Double maxClockMhz;
        Double cpuLoadPct;
        Double cpuPackagePowerW;
        Double cpuCoreVoltageV;
        final List<CpuSensorReading> otherCpuSensors = new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    private void traverseLhmNode(Map<String, Object> node, boolean inCpuBranch, String currentCategory, LhmScanResult scan) {
        if (node == null) return;

        String text = strVal(node.get("Text"));
        String type = strVal(node.get("Type"));
        String sensorId = strVal(node.get("SensorId")).toLowerCase(Locale.ROOT);
        String imageUrl = strVal(node.get("ImageURL")).toLowerCase(Locale.ROOT);
        String valueStr = strVal(node.get("Value"));
        String minStr = strVal(node.get("Min"));
        String maxStr = strVal(node.get("Max"));

        boolean nextInCpuBranch = updateCpuBranchFlag(inCpuBranch, text, imageUrl, sensorId);
        String nextCategory = detectCategory(currentCategory, text, type, imageUrl);

        Object childrenObj = node.get("Children");
        boolean hasChildren = childrenObj instanceof List<?> list && !list.isEmpty();

        boolean isCpuSensorId = sensorId.contains("/cpu/") || sensorId.contains("/intelcpu/") || sensorId.contains("/amdcpu/");
        boolean inCpu = nextInCpuBranch || isCpuSensorId;

        if (!hasChildren && inCpu && !valueStr.isEmpty()) {
            String effectiveType = !type.isEmpty() ? type : inferTypeFromSensorId(sensorId, nextCategory);
            String lowerType = effectiveType.toLowerCase(Locale.ROOT);
            String lowerText = text.toLowerCase(Locale.ROOT);

            if ("temperature".equals(lowerType) || sensorId.contains("/temperature/")) {
                Double celsius = parseTemperatureCelsius(valueStr);
                if (celsius != null) {
                    if (lowerText.equals("cpu package") || lowerText.equals("package")) {
                        if (scan.cpuPackageTemp == null) {
                            scan.cpuPackageTemp = celsius;
                            scan.cpuPackageLabel = text;
                        }
                    } else if (lowerText.equals("core average") || lowerText.contains("core average")) {
                        if (scan.coreAverageTemp == null) {
                            scan.coreAverageTemp = celsius;
                            scan.coreAverageLabel = text;
                        }
                    } else if (lowerText.contains("tctl/tdie") || lowerText.equals("cpu (tctl/tdie)")) {
                        if (scan.tctlTdieTemp == null) {
                            scan.tctlTdieTemp = celsius;
                            scan.tctlTdieLabel = text;
                        }
                    } else if (lowerText.equals("core max") || lowerText.contains("core max")) {
                        if (scan.coreMaxTemp == null) {
                            scan.coreMaxTemp = celsius;
                            scan.coreMaxLabel = text;
                        }
                    } else if ((lowerText.contains("core #") || lowerText.startsWith("p-core")
                            || lowerText.startsWith("e-core") || lowerText.contains("cpu core"))
                            && !lowerText.contains("distance")) {
                        scan.individualCoreTemps.add(celsius);
                        scan.coreTempReadings.add(new CoreTempReading(text, celsius, sensorId));
                    } else if ((lowerText.contains("cpu") || lowerText.contains("ccd") || lowerText.contains("die"))
                            && !lowerText.contains("distance") && scan.genericCpuTemp == null) {
                        scan.genericCpuTemp = celsius;
                        scan.genericCpuLabel = text;
                    }
                    if (scan.otherCpuSensors.size() < 48) {
                        scan.otherCpuSensors.add(new CpuSensorReading(text, "Temperature", celsius, "°C", valueStr, minStr, maxStr, sensorId));
                    }
                }
            } else if ("clock".equals(lowerType) || sensorId.contains("/clock/")) {
                Double mhz = parseClockMhz(valueStr);
                if (mhz != null) {
                    if (!lowerText.contains("bus")) {
                        scan.coreClocksMhz.add(mhz);
                        Double maxMhz = parseClockMhz(maxStr);
                        if (maxMhz != null && (scan.maxClockMhz == null || maxMhz > scan.maxClockMhz)) {
                            scan.maxClockMhz = maxMhz;
                        }
                    }
                    if (scan.otherCpuSensors.size() < 48) {
                        scan.otherCpuSensors.add(new CpuSensorReading(text, "Clock", mhz, "MHz", valueStr, minStr, maxStr, sensorId));
                    }
                }
            } else if ("load".equals(lowerType) || sensorId.contains("/load/")) {
                Double pct = parseSensorNumber(valueStr, 0.0, 100.0);
                if (pct != null) {
                    if ((lowerText.equals("cpu total") || lowerText.equals("total")) && scan.cpuLoadPct == null) {
                        scan.cpuLoadPct = round1(pct);
                    }
                    if (scan.otherCpuSensors.size() < 48 && (lowerText.contains("total") || lowerText.contains("max"))) {
                        scan.otherCpuSensors.add(new CpuSensorReading(text, "Load", round1(pct), "%", valueStr, minStr, maxStr, sensorId));
                    }
                }
            } else if ("power".equals(lowerType) || sensorId.contains("/power/")) {
                Double watts = parseSensorNumber(valueStr, 0.0, 1000.0);
                if (watts != null) {
                    if ((lowerText.contains("package") || lowerText.contains("cpu")) && scan.cpuPackagePowerW == null) {
                        scan.cpuPackagePowerW = round2(watts);
                    }
                    if (scan.otherCpuSensors.size() < 48) {
                        scan.otherCpuSensors.add(new CpuSensorReading(text, "Power", round2(watts), "W", valueStr, minStr, maxStr, sensorId));
                    }
                }
            } else if ("voltage".equals(lowerType) || sensorId.contains("/voltage/")) {
                Double volts = parseSensorNumber(valueStr, 0.0, 5.0);
                if (volts != null) {
                    if ((lowerText.contains("core") || lowerText.contains("vcore") || lowerText.contains("vid")) && scan.cpuCoreVoltageV == null) {
                        scan.cpuCoreVoltageV = round4(volts);
                    }
                    if (scan.otherCpuSensors.size() < 48 && (lowerText.contains("core") || lowerText.contains("vcore"))) {
                        scan.otherCpuSensors.add(new CpuSensorReading(text, "Voltage", round4(volts), "V", valueStr, minStr, maxStr, sensorId));
                    }
                }
            }
        }

        if (childrenObj instanceof List<?> children) {
            for (Object child : children) {
                if (child instanceof Map<?, ?> childMap) {
                    traverseLhmNode((Map<String, Object>) childMap, nextInCpuBranch, nextCategory, scan);
                }
            }
        }
    }

    private static String detectCategory(String current, String text, String type, String imageUrl) {
        if ("temperatures".equalsIgnoreCase(text) || imageUrl.contains("temperature") || "temperature".equalsIgnoreCase(type)) return "Temperature";
        if ("clocks".equalsIgnoreCase(text) || imageUrl.contains("clock") || "clock".equalsIgnoreCase(type)) return "Clock";
        if ("load".equalsIgnoreCase(text) || imageUrl.contains("load") || "load".equalsIgnoreCase(type)) return "Load";
        if ("powers".equalsIgnoreCase(text) || imageUrl.contains("power") || "power".equalsIgnoreCase(type)) return "Power";
        if ("voltages".equalsIgnoreCase(text) || imageUrl.contains("voltage") || "voltage".equalsIgnoreCase(type)) return "Voltage";
        return current;
    }

    private static String inferTypeFromSensorId(String sensorId, String fallbackCategory) {
        if (sensorId.contains("/temperature/")) return "Temperature";
        if (sensorId.contains("/clock/")) return "Clock";
        if (sensorId.contains("/load/")) return "Load";
        if (sensorId.contains("/power/")) return "Power";
        if (sensorId.contains("/voltage/")) return "Voltage";
        return fallbackCategory != null ? fallbackCategory : "";
    }

    static Double parseClockMhz(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) return null;
        String trimmed = rawValue.trim();
        if ("-".equals(trimmed) || "N/A".equalsIgnoreCase(trimmed)) return null;
        Matcher m = TEMP_NUMBER_PATTERN.matcher(trimmed);
        if (!m.find()) return null;
        try {
            double val = Double.parseDouble(m.group(1).replace(',', '.'));
            if (trimmed.toUpperCase(Locale.ROOT).contains("GHZ")) {
                val *= 1000.0;
            }
            if (!Double.isFinite(val) || val <= 0.0 || val > 15000.0) return null;
            return round1(val);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Double parseSensorNumber(String rawValue, double minVal, double maxVal) {
        if (rawValue == null || rawValue.isBlank()) return null;
        String trimmed = rawValue.trim();
        if ("-".equals(trimmed) || "N/A".equalsIgnoreCase(trimmed)) return null;
        Matcher m = TEMP_NUMBER_PATTERN.matcher(trimmed);
        if (!m.find()) return null;
        try {
            double val = Double.parseDouble(m.group(1).replace(',', '.'));
            if (!Double.isFinite(val) || val < minVal || val > maxVal) return null;
            return val;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean updateCpuBranchFlag(boolean current, String text, String imageUrl, String sensorId) {
        String t = text.toLowerCase(Locale.ROOT);
        if (imageUrl.contains("cpu.png")
                || sensorId.contains("/intelcpu/")
                || sensorId.contains("/amdcpu/")
                || sensorId.contains("/cpu/")) {
            return true;
        }
        if (imageUrl.contains("nvidia") || imageUrl.contains("ati") || imageUrl.contains("gpu")
                || imageUrl.contains("hdd") || imageUrl.contains("ssd") || imageUrl.contains("mainboard")
                || imageUrl.contains("ram") || imageUrl.contains("nic") || imageUrl.contains("battery")) {
            return false;
        }
        if (t.contains("nvidia") || t.contains("geforce") || t.contains("radeon")
                || t.contains("nvme") || t.contains("samsung ssd") || t.contains("kingston")) {
            return false;
        }
        if (t.contains("intel") || t.contains("amd ") || t.contains("ryzen")
                || t.contains("xeon") || t.contains("epyc") || t.contains("core(tm)")
                || t.equals("cpu")) {
            return true;
        }
        return current;
    }

    static Double parseTemperatureCelsius(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) return null;
        String trimmed = rawValue.trim();
        if ("-".equals(trimmed) || "N/A".equalsIgnoreCase(trimmed)) return null;

        Matcher m = TEMP_NUMBER_PATTERN.matcher(trimmed);
        if (!m.find()) return null;

        try {
            double val = Double.parseDouble(m.group(1).replace(',', '.'));
            String upper = trimmed.toUpperCase(Locale.ROOT);
            if (upper.contains("°F") || upper.endsWith(" F") || upper.endsWith("F")) {
                val = (val - 32.0) * (5.0 / 9.0);
            }
            if (!Double.isFinite(val) || val <= 0.0 || val >= 130.0) {
                return null;
            }
            return round2(val);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    Map<String, Object> sampleOnce() {
        long now = System.currentTimeMillis();
        LhmDiscovery disc = latestLhmDiscovery;
        LhmTempResult lhm = latestLhmReading;
        if (lhm == null || (lhm.fetchedAtMs() > 0 && now - lhm.fetchedAtMs() > LHM_STALE_THRESHOLD_MS)) {
            lhm = LhmTempResult.offline("SENSOR_PROVIDER_OFFLINE", LHM_ENDPOINT, DEFAULT_LHM_PORT,
                    "Sensor probe stale or LibreHardwareMonitor not running", now);
        }

        RawSensorReading otherSensors = isWindows ? latestWindowsOtherSensors : (isLinux ? readLinuxOtherSensors() : latestWindowsOtherSensors);
        Integer effectivePort = lhm.activePort() != null
                ? lhm.activePort()
                : (disc.listeningPort() != null ? disc.listeningPort()
                : (disc.configuredPort() != null ? disc.configuredPort() : DEFAULT_LHM_PORT));
        String effectiveUrl = lhm.activeUrl() != null ? lhm.activeUrl() : ("http://127.0.0.1:" + effectivePort + "/data.json");

        Double effectiveClockMhz = testClockMhzOverride != null
                ? testClockMhzOverride
                : (lhm.lhmCpuClockMhz() != null ? lhm.lhmCpuClockMhz() : otherSensors.cpuClockMhz());
        Double effectiveMaxClockMhz = testMaxClockMhzOverride != null
                ? testMaxClockMhzOverride
                : (lhm.lhmCpuMaxClockMhz() != null ? lhm.lhmCpuMaxClockMhz() : otherSensors.cpuMaxClockMhz());
        String effectiveClockSource = testClockMhzOverride != null
                ? "TestOverride"
                : (lhm.lhmCpuClockMhz() != null ? "LibreHardwareMonitor (CPU Clock)" : otherSensors.clockSource());

        latestEffectiveClockMhz = effectiveClockMhz;
        latestEffectiveMaxClockMhz = effectiveMaxClockMhz;

        RawSensorReading combinedSensors = new RawSensorReading(
                lhm.cpuTempC(),
                lhm.sourceDescription(),
                lhm.providerOnline(),
                lhm.providerStatus(),
                effectiveUrl,
                effectivePort,
                disc.processRunning(),
                lhm.providerOnline() ? Boolean.TRUE : disc.webServerEnabled(),
                disc.listeningPort() != null ? disc.listeningPort() : (lhm.providerOnline() ? effectivePort : null),
                lhm.sensorLabel(),
                lhm.errorMessage(),
                effectiveClockMhz,
                effectiveMaxClockMhz,
                effectiveClockSource,
                otherSensors.pageFaultRatePerSec(),
                otherSensors.pageFaultSource(),
                otherSensors.processWorkingSetBytes(),
                lhm.cpuPackageTempC(),
                lhm.coreAverageTempC(),
                lhm.cpuCoreTemps(),
                lhm.cpuLoadPct(),
                lhm.cpuPackagePowerW(),
                lhm.cpuCoreVoltageV(),
                lhm.otherCpuSensors()
        );

        MemoryMXBean memBean = ManagementFactory.getMemoryMXBean();
        long jvmHeapUsed = memBean.getHeapMemoryUsage().getUsed();
        long jvmNonHeapUsed = memBean.getNonHeapMemoryUsage().getUsed();

        Long totalRamBytes = null;
        Long availableRamBytes = null;
        Long usedRamBytes = null;
        Double ramUsedPct = null;
        String ramSource = "Unavailable";

        java.lang.management.OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            long total = sunOs.getTotalMemorySize();
            long free = sunOs.getFreeMemorySize();
            if (total > 0 && free >= 0) {
                totalRamBytes = total;
                availableRamBytes = testAvailableRamBytesOverride != null
                        ? Math.max(0L, Math.min(total, testAvailableRamBytesOverride))
                        : free;
                usedRamBytes = Math.max(0L, total - availableRamBytes);
                ramUsedPct = round2((usedRamBytes * 100.0) / total);
                ramSource = testAvailableRamBytesOverride != null ? "OperatingSystemMXBean (TestOverride)" : "OperatingSystemMXBean";
            }
        }

        Double cpuTempC = combinedSensors.cpuTempC();
        Double heatingRateCPerSec = updateAndComputeHeatingRate(now, cpuTempC);
        Double heatingRateCPerMin = heatingRateCPerSec != null ? round2(heatingRateCPerSec * 60.0) : null;

        ModelInspection modelInfo = inspectLoadedModels();
        long processBaselineBytes = combinedSensors.processWorkingSetBytes() != null && combinedSensors.processWorkingSetBytes() > 0
                ? combinedSensors.processWorkingSetBytes()
                : (jvmHeapUsed + jvmNonHeapUsed);

        long effectiveDrainMs = getEffectiveDrainDeadlineMs();
        double drainWindowSec = effectiveDrainMs / 1000.0;

        Map<String, Object> evaluated = evaluateSnapshot(
                now,
                cpuTempC,
                heatingRateCPerSec,
                heatingRateCPerMin,
                combinedSensors,
                totalRamBytes,
                availableRamBytes,
                usedRamBytes,
                ramUsedPct,
                ramSource,
                jvmHeapUsed,
                jvmNonHeapUsed,
                processBaselineBytes,
                drainWindowSec,
                modelInfo
        );

        latestSnapshot.set(evaluated);

        @SuppressWarnings("unchecked")
        Map<String, Object> predictiveMap = (Map<String, Object>) evaluated.get("predictive");
        Double predictedPeak = (Double) predictiveMap.get("predictedPostSwapPeakTempC");

        HistoryPoint point = new HistoryPoint(
                now,
                cpuTempC,
                heatingRateCPerSec,
                combinedSensors.cpuClockMhz(),
                toMb(availableRamBytes),
                toMb(usedRamBytes),
                ramUsedPct,
                combinedSensors.pageFaultRatePerSec(),
                predictedPeak
        );
        synchronized (historyBuffer) {
            if (historyBuffer.size() >= HISTORY_CAPACITY) {
                historyBuffer.removeFirst();
            }
            historyBuffer.addLast(point);
        }

        for (Consumer<Map<String, Object>> listener : telemetryListeners) {
            try {
                listener.accept(evaluated);
            } catch (Exception e) {
                log.warn("Telemetry listener error: {}", e.getMessage());
            }
        }

        return evaluated;
    }

    @SuppressWarnings("unchecked")
    public SwapAdmissionEvaluation evaluateSwapAdmission(String targetVersionId, boolean isSelfHealing) {
        Map<String, Object> snap = latestSnapshot.get();
        if (snap == null) {
            snap = sampleOnce();
        }

        Map<String, Object> metrics = (Map<String, Object>) snap.get("metrics");
        Map<String, Object> predictive = (Map<String, Object>) snap.get("predictive");
        Map<String, Object> sources = (Map<String, Object>) snap.get("sensorSources");

        Double cpuTempC = toDoubleOrNull(metrics.get("cpuTempC"));
        Double heatingRate = toDoubleOrNull(metrics.get("heatingRateCPerSec"));
        Long availableRam = toLongVal(metrics.get("availableRamBytes"));
        long processBaseline = toLongVal(predictive.get("processBaselineBytes")) != null
                ? toLongVal(predictive.get("processBaselineBytes")) : 0L;
        long activeBytes = toLongVal(predictive.get("activeModelFileBytes")) != null
                ? toLongVal(predictive.get("activeModelFileBytes")) : 0L;
        long targetBytes = resolveModelFileBytes(targetVersionId, activeBytes);
        long effectiveDrainMs = getEffectiveDrainDeadlineMs();
        double drainWindowSec = effectiveDrainMs / 1000.0;
        double clockRatio = getCurrentClockRatio();

        Double predictedPeak = null;
        if (cpuTempC != null) {
            double slope = heatingRate != null ? Math.max(0.0, heatingRate) : 0.0;
            predictedPeak = round2(cpuTempC + slope * drainWindowSec);
        }

        long activeSessionEst = activeBytes > 0 ? activeBytes : 0L;
        long targetSessionEst = targetBytes > 0 ? targetBytes : activeSessionEst;
        long dualSessionBytes = processBaseline + activeSessionEst + targetSessionEst;
        long incrementalSwapBytes = Math.max(32L * 1024 * 1024L, activeSessionEst + targetSessionEst);
        Long headroom = availableRam != null ? availableRam - incrementalSwapBytes : null;
        Boolean ramSufficient = headroom != null ? headroom >= 0L : null;
        boolean providerOnline = Boolean.TRUE.equals(sources.get("temperatureProviderOnline"));

        double maxTemp = zdtConfig.getHardware() != null ? zdtConfig.getHardware().getNormalAdmissionMaxTempC() : NORMAL_ADMISSION_MAX_TEMP_C;
        boolean failClosedOffline = zdtConfig.getHardware() != null && zdtConfig.getHardware().isFailClosedOnOfflineSensor();

        boolean allowed;
        String status;
        String reason;

        if (Boolean.FALSE.equals(ramSufficient)) {
            if (isSelfHealing && targetBytes > 0 && targetBytes <= activeBytes) {
                allowed = true;
                status = "SELF_HEALING_BYPASS";
                reason = "Authorized INT8 fallback reduces memory footprint during low RAM";
            } else {
                allowed = false;
                status = "DENIED_RAM";
                reason = String.format(Locale.US,
                        "Insufficient RAM for dual-session swap (available=%d MB, required=%d MB)",
                        availableRam != null ? availableRam / 1048576L : 0L,
                        dualSessionBytes / 1048576L);
            }
        } else if (isSelfHealing) {
            allowed = true;
            status = "SELF_HEALING_BYPASS";
            reason = "Authorized INT8 thermal/RAM self-healing fallback permitted";
        } else if (cpuTempC != null && cpuTempC >= maxTemp) {
            allowed = false;
            status = "DENIED_THERMAL";
            reason = String.format(Locale.US,
                    "CPU temperature %.1f°C >= %.1f°C admission safety ceiling", cpuTempC, maxTemp);
        } else if (predictedPeak != null && predictedPeak >= maxTemp) {
            allowed = false;
            status = "DENIED_PREDICTIVE_THERMAL";
            reason = String.format(Locale.US,
                    "Predicted post-swap peak %.1f°C >= %.1f°C admission limit (T=%.1f°C, dT/dt=%.2f°C/s, drain=%.1fs)",
                    predictedPeak, maxTemp, cpuTempC, heatingRate != null ? heatingRate : 0.0, drainWindowSec);
        } else if (cpuTempC == null && failClosedOffline) {
            allowed = false;
            status = "DENIED_SENSOR_OFFLINE";
            reason = "Hardware thermal sensor offline and fail-closed mode enabled";
        } else if (cpuTempC == null) {
            allowed = true;
            status = "ALLOWED_SENSOR_UNAVAILABLE";
            reason = "RAM headroom sufficient; thermal sensor offline (graceful degradation)";
        } else {
            allowed = true;
            status = "ALLOWED";
            reason = String.format(Locale.US,
                    "Thermal (%.1f°C, peak %.1f°C < %.1f°C) and dual-session RAM headroom OK",
                    cpuTempC, predictedPeak != null ? predictedPeak : cpuTempC, maxTemp);
        }

        return new SwapAdmissionEvaluation(
                targetVersionId, allowed, status, reason,
                cpuTempC, heatingRate, predictedPeak,
                drainWindowSec, effectiveDrainMs, clockRatio,
                activeBytes, targetBytes, dualSessionBytes,
                availableRam, headroom, ramSufficient,
                providerOnline, isSelfHealing
        );
    }

    private long resolveModelFileBytes(String versionId, long fallbackBytes) {
        if (versionId != null) {
            Collection<ModelVersion> loaded = versionManager.getLoadedVersions();
            if (loaded != null) {
                for (ModelVersion mv : loaded) {
                    if (versionId.equals(mv.getVersionId()) && mv.getModelFileBytes() > 0) {
                        return mv.getModelFileBytes();
                    }
                }
            }
            if (zdtConfig.getModels() != null && zdtConfig.getModels().containsKey(versionId)) {
                long sz = safeFileSize(zdtConfig.getModels().get(versionId).getPath());
                if (sz > 0) return sz;
            }
        }
        return fallbackBytes;
    }

    private static Double toDoubleOrNull(Object val) {
        return val instanceof Number n ? n.doubleValue() : null;
    }

    private static Long toLongVal(Object val) {
        return val instanceof Number n ? n.longValue() : null;
    }

    Map<String, Object> evaluateSnapshot(
            long timestampMs,
            Double cpuTempC,
            Double heatingRateCPerSec,
            Double heatingRateCPerMin,
            RawSensorReading sensors,
            Long totalRamBytes,
            Long availableRamBytes,
            Long usedRamBytes,
            Double ramUsedPct,
            String ramSource,
            long jvmHeapUsed,
            long jvmNonHeapUsed,
            long processBaselineBytes,
            double drainWindowSec,
            ModelInspection modelInfo
    ) {
        Double predictedPostSwapPeakTempC = null;
        if (cpuTempC != null) {
            double slope = heatingRateCPerSec != null ? Math.max(0.0, heatingRateCPerSec) : 0.0;
            predictedPostSwapPeakTempC = round2(cpuTempC + slope * drainWindowSec);
        }

        long singleSessionRamBytes = modelInfo.activeModelFileBytes() > 0
                ? modelInfo.activeModelFileBytes() * 2L
                : (jvmHeapUsed + jvmNonHeapUsed);
        long estimatedDualSessionRamBytes = processBaselineBytes + singleSessionRamBytes;
        long incrementalSwapRamBytes = Math.max(32L * 1024 * 1024L, singleSessionRamBytes);

        Long availableRamHeadroomBytes = availableRamBytes != null
                ? availableRamBytes - incrementalSwapRamBytes
                : null;
        Boolean ramSufficient = availableRamHeadroomBytes != null
                ? availableRamHeadroomBytes >= 0L
                : null;

        Boolean normalAdmissionAllowed;
        String admissionStatusText;
        double maxAdmissionTemp = zdtConfig.getHardware() != null ? zdtConfig.getHardware().getNormalAdmissionMaxTempC() : NORMAL_ADMISSION_MAX_TEMP_C;
        double selfHealingTemp = zdtConfig.getHardware() != null ? zdtConfig.getHardware().getSelfHealingTriggerTempC() : SELF_HEALING_TRIGGER_TEMP_C;
        double restoreTemp = zdtConfig.getHardware() != null ? zdtConfig.getHardware().getRestoreFp32BelowTempC() : RESTORE_FP32_BELOW_TEMP_C;

        if (cpuTempC != null && ramSufficient != null) {
            boolean tempOk = cpuTempC < maxAdmissionTemp
                    && (predictedPostSwapPeakTempC == null || predictedPostSwapPeakTempC < maxAdmissionTemp);
            boolean allowed = tempOk && ramSufficient;
            normalAdmissionAllowed = allowed;
            admissionStatusText = allowed ? "ALLOWED" : "DENIED";
        } else if (Boolean.FALSE.equals(ramSufficient)) {
            normalAdmissionAllowed = false;
            admissionStatusText = "DENIED (Insufficient RAM)";
        } else {
            normalAdmissionAllowed = null;
            admissionStatusText = sensors.tempProviderOnline() ? "UNVERIFIED (Sensor N/A)" : "UNVERIFIED (Provider Offline)";
        }

        Boolean selfHealingTriggered;
        if (cpuTempC != null && ramSufficient != null) {
            selfHealingTriggered = cpuTempC >= selfHealingTemp
                    || (predictedPostSwapPeakTempC != null && predictedPostSwapPeakTempC >= maxAdmissionTemp)
                    || !ramSufficient;
        } else if (Boolean.FALSE.equals(ramSufficient)) {
            selfHealingTriggered = true;
        } else if (cpuTempC != null && (cpuTempC >= selfHealingTemp
                || (predictedPostSwapPeakTempC != null && predictedPostSwapPeakTempC >= maxAdmissionTemp))) {
            selfHealingTriggered = true;
        } else {
            selfHealingTriggered = null;
        }

        String healthStatus;
        String healthReason;
        if ((cpuTempC != null && cpuTempC >= NORMAL_ADMISSION_MAX_TEMP_C) || Boolean.FALSE.equals(ramSufficient)) {
            healthStatus = "CRITICAL";
            if (cpuTempC != null && cpuTempC >= NORMAL_ADMISSION_MAX_TEMP_C && Boolean.FALSE.equals(ramSufficient)) {
                healthReason = String.format(Locale.US, "CPU temperature %.1f°C >= %.0f°C and insufficient RAM headroom", cpuTempC, NORMAL_ADMISSION_MAX_TEMP_C);
            } else if (cpuTempC != null && cpuTempC >= NORMAL_ADMISSION_MAX_TEMP_C) {
                healthReason = String.format(Locale.US, "CPU temperature %.1f°C reached admission ceiling (>= %.0f°C)", cpuTempC, NORMAL_ADMISSION_MAX_TEMP_C);
            } else {
                healthReason = "Available RAM below estimated dual-session swap requirement";
            }
        } else if ((cpuTempC != null && cpuTempC >= SELF_HEALING_TRIGGER_TEMP_C)
                || (predictedPostSwapPeakTempC != null && predictedPostSwapPeakTempC >= NORMAL_ADMISSION_MAX_TEMP_C)) {
            healthStatus = "WARNING";
            if (cpuTempC != null && cpuTempC >= SELF_HEALING_TRIGGER_TEMP_C) {
                healthReason = String.format(Locale.US, "CPU temperature %.1f°C >= %.0f°C self-healing trigger threshold", cpuTempC, SELF_HEALING_TRIGGER_TEMP_C);
            } else {
                healthReason = String.format(Locale.US, "Predicted post-swap peak %.1f°C >= %.0f°C limit", predictedPostSwapPeakTempC, NORMAL_ADMISSION_MAX_TEMP_C);
            }
        } else if (cpuTempC == null || ramSufficient == null) {
            healthStatus = "WARNING";
            if (cpuTempC == null) {
                if (sensors.tempProviderOnline()) {
                    healthReason = "LibreHardwareMonitor online, but CPU temperature sensor unavailable (N/A)";
                } else if ("LHM_NOT_RUNNING".equals(sensors.tempProviderStatus())) {
                    healthReason = "Sensor Provider Offline — LibreHardwareMonitor is not running on this host";
                } else if ("WEBSERVER_DISABLED".equals(sensors.tempProviderStatus())) {
                    healthReason = "Sensor Provider Offline — LibreHardwareMonitor is running, but its Remote Web Server is disabled or not listening";
                } else {
                    healthReason = "Sensor Provider Offline — LibreHardwareMonitor not reachable at " + sensors.tempProviderUrl();
                }
            } else {
                healthReason = "OS memory telemetry unavailable (N/A)";
            }
        } else {
            healthStatus = "NORMAL";
            healthReason = String.format(Locale.US, "CPU %.1f°C (< %.0f°C) and sufficient RAM headroom", cpuTempC, NORMAL_ADMISSION_MAX_TEMP_C);
        }

        SelfHealingStatusProvider provider = selfHealingStatusProvider;
        SelfHealingStatusView healingView = provider != null
                ? provider.currentStatus(cpuTempC, ramSufficient, predictedPostSwapPeakTempC,
                sensors.tempProviderOnline(), modelInfo.int8ModelAvailable())
                : null;

        String policyCondition;
        String policyDetail;
        if (cpuTempC == null || ramSufficient == null) {
            policyCondition = sensors.tempProviderOnline() ? "SENSOR_UNAVAILABLE" : "SENSOR_PROVIDER_OFFLINE";
            policyDetail = sensors.tempProviderOnline()
                    ? "CPU temperature or RAM sensor unavailable; thermal self-healing armed for RAM pressure while awaiting thermal reading."
                    : "LibreHardwareMonitor is offline at " + sensors.tempProviderUrl() + ". Thermal self-healing awaits sensor connection; RAM gate remains active.";
        } else if (cpuTempC >= selfHealingTemp || (predictedPostSwapPeakTempC != null && predictedPostSwapPeakTempC >= maxAdmissionTemp) || !ramSufficient) {
            policyCondition = "TRIGGER_SELF_HEALING";
            policyDetail = modelInfo.int8ModelAvailable()
                    ? (healingView != null && healingView.detailOverride() != null
                        ? healingView.detailOverride()
                        : "Threshold exceeded (>= 78°C, predicted peak >= 80°C, or insufficient RAM). Autonomous INT8 fallback active.")
                    : "Threshold exceeded (>= 78°C or insufficient RAM). No INT8 fallback model registered.";
        } else if (cpuTempC < restoreTemp && ramSufficient) {
            policyCondition = "RESTORE_FP32_ELIGIBLE";
            policyDetail = healingView != null && healingView.detailOverride() != null
                    ? healingView.detailOverride()
                    : "CPU < 68°C with sufficient RAM. FP32 operating criteria met.";
        } else {
            policyCondition = "HYSTERESIS_HOLD";
            policyDetail = healingView != null && healingView.detailOverride() != null
                    ? healingView.detailOverride()
                    : "Temperature in 68°C–78°C hysteresis band with sufficient RAM; holding current precision.";
        }

        String temperatureTrend = "N/A";
        if (cpuTempC != null && heatingRateCPerSec != null) {
            if (heatingRateCPerSec > 0.05) {
                temperatureTrend = "HEATING";
            } else if (heatingRateCPerSec < -0.05) {
                temperatureTrend = "COOLING";
            } else {
                temperatureTrend = "STABLE";
            }
        }

        Double temp60sMinC = null;
        Double temp60sMaxC = null;
        Double temp60sFirstC = null;
        synchronized (historyBuffer) {
            for (HistoryPoint hp : historyBuffer) {
                if (hp.cpuTempC() != null) {
                    if (temp60sFirstC == null) temp60sFirstC = hp.cpuTempC();
                    temp60sMinC = temp60sMinC == null ? hp.cpuTempC() : Math.min(temp60sMinC, hp.cpuTempC());
                    temp60sMaxC = temp60sMaxC == null ? hp.cpuTempC() : Math.max(temp60sMaxC, hp.cpuTempC());
                }
            }
        }
        if (cpuTempC != null) {
            if (temp60sFirstC == null) temp60sFirstC = cpuTempC;
            temp60sMinC = temp60sMinC == null ? cpuTempC : Math.min(temp60sMinC, cpuTempC);
            temp60sMaxC = temp60sMaxC == null ? cpuTempC : Math.max(temp60sMaxC, cpuTempC);
        }
        Double temp60sDeltaC = (cpuTempC != null && temp60sFirstC != null) ? round2(cpuTempC - temp60sFirstC) : null;

        Long lastSuccessMs = lastSuccessfulSensorUpdateMs;
        String lastSuccessIso = lastSuccessMs != null ? Instant.ofEpochMilli(lastSuccessMs).toString() : null;

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("cpuTempC", cpuTempC);
        metrics.put("cpuPackageTempC", sensors.cpuPackageTempC());
        metrics.put("coreAverageTempC", sensors.coreAverageTempC());
        metrics.put("cpuCoreTemps", sensors.cpuCoreTemps() != null ? sensors.cpuCoreTemps() : List.of());
        metrics.put("heatingRateCPerSec", heatingRateCPerSec);
        metrics.put("heatingRateCPerMin", heatingRateCPerMin);
        metrics.put("temperatureTrend", temperatureTrend);
        metrics.put("temp60sMinC", temp60sMinC);
        metrics.put("temp60sMaxC", temp60sMaxC);
        metrics.put("temp60sDeltaC", temp60sDeltaC);
        metrics.put("cpuClockMhz", sensors.cpuClockMhz());
        metrics.put("cpuMaxClockMhz", sensors.cpuMaxClockMhz());
        metrics.put("cpuLoadPct", sensors.cpuLoadPct());
        metrics.put("cpuPackagePowerW", sensors.cpuPackagePowerW());
        metrics.put("cpuCoreVoltageV", sensors.cpuCoreVoltageV());
        metrics.put("otherCpuSensors", sensors.otherCpuSensors() != null ? sensors.otherCpuSensors() : List.of());
        metrics.put("totalRamBytes", totalRamBytes);
        metrics.put("availableRamBytes", availableRamBytes);
        metrics.put("usedRamBytes", usedRamBytes);
        metrics.put("ramUsedPct", ramUsedPct);
        metrics.put("pageFaultRatePerSec", sensors.pageFaultRatePerSec());
        metrics.put("processWorkingSetBytes", sensors.processWorkingSetBytes());
        metrics.put("jvmHeapUsedBytes", jvmHeapUsed);
        metrics.put("jvmNonHeapUsedBytes", jvmNonHeapUsed);

        Map<String, Object> sensorSources = new LinkedHashMap<>();
        sensorSources.put("temperatureSource", sensors.tempSource());
        sensorSources.put("temperatureProviderOnline", sensors.tempProviderOnline());
        sensorSources.put("temperatureProviderStatus", sensors.tempProviderStatus());
        sensorSources.put("temperatureProviderUrl", sensors.tempProviderUrl());
        sensorSources.put("temperatureConfiguredPort", sensors.tempConfiguredPort());
        sensorSources.put("lhmProcessRunning", sensors.lhmProcessRunning());
        sensorSources.put("lhmWebServerEnabled", sensors.lhmWebServerEnabled());
        sensorSources.put("lhmListeningPort", sensors.lhmListeningPort());
        sensorSources.put("temperatureSensorLabel", sensors.tempSensorLabel());
        sensorSources.put("temperatureError", sensors.tempError());
        sensorSources.put("lastSuccessfulSensorUpdateMs", lastSuccessMs);
        sensorSources.put("lastSuccessfulSensorUpdateIso", lastSuccessIso);
        sensorSources.put("clockSource", sensors.clockSource());
        sensorSources.put("ramSource", ramSource);
        sensorSources.put("pageFaultSource", sensors.pageFaultSource());

        double clockRatio = 1.0;
        if (sensors.cpuClockMhz() != null && sensors.cpuMaxClockMhz() != null
                && sensors.cpuMaxClockMhz() > 0.0 && sensors.cpuClockMhz() > 0.0) {
            clockRatio = round4(Math.max(0.25, Math.min(1.5, sensors.cpuClockMhz() / sensors.cpuMaxClockMhz())));
        }
        long effectiveDrainMs = Math.round(drainWindowSec * 1000.0);

        Map<String, Object> predictive = new LinkedHashMap<>();
        predictive.put("currentCpuTempC", cpuTempC);
        predictive.put("temperatureTrend", temperatureTrend);
        predictive.put("heatingRateCPerSec", heatingRateCPerSec);
        predictive.put("predictedPostSwapPeakTempC", predictedPostSwapPeakTempC);
        predictive.put("isPrediction", true);
        predictive.put("drainWindowSec", drainWindowSec);
        predictive.put("effectiveDrainDeadlineMs", effectiveDrainMs);
        predictive.put("cpuClockRatio", clockRatio);
        predictive.put("activeModelFileBytes", modelInfo.activeModelFileBytes());
        predictive.put("processBaselineBytes", processBaselineBytes);
        predictive.put("estimatedSingleSessionRamBytes", singleSessionRamBytes);
        predictive.put("estimatedDualSessionRamBytes", estimatedDualSessionRamBytes);
        predictive.put("availableRamHeadroomBytes", availableRamHeadroomBytes);
        predictive.put("ramSufficient", ramSufficient);
        predictive.put("predictionBasis", cpuTempC != null
                ? String.format(Locale.US, "T_cur + max(dT/dt, 0) × %.1fs adaptive drain window (clock ratio %.2f); dual-session = process baseline + 2× model footprint", drainWindowSec, clockRatio)
                : "Temperature prediction N/A (sensor unavailable); dual-session = process baseline + 2× model footprint");

        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("normalAdmissionMaxTempC", maxAdmissionTemp);
        thresholds.put("selfHealingTriggerTempC", selfHealingTemp);
        thresholds.put("restoreFp32BelowTempC", restoreTemp);

        String shStatus = healingView != null ? healingView.selfHealingStatus() : "UNAVAILABLE";
        String recStatus = healingView != null ? healingView.recoveryStatus() : "UNAVAILABLE";

        Map<String, Object> safety = new LinkedHashMap<>();
        safety.put("healthStatus", healthStatus);
        safety.put("healthReason", healthReason);
        safety.put("normalAdmissionAllowed", normalAdmissionAllowed);
        safety.put("admissionStatusText", admissionStatusText);
        safety.put("selfHealingTriggered", selfHealingTriggered);
        safety.put("selfHealingStatus", shStatus);
        safety.put("recoveryStatus", recStatus);
        safety.put("fallbackActive", healingView != null && healingView.fallbackActive());
        safety.put("restoreTargetVersionId", healingView != null ? healingView.restoreTargetVersionId() : null);
        safety.put("fallbackVersionId", healingView != null ? healingView.fallbackVersionId() : null);
        safety.put("lastHealingEvent", healingView != null ? healingView.lastEventSummary() : null);
        safety.put("lastHealingEventAtMs", healingView != null ? healingView.lastEventAtMs() : null);
        safety.put("policyCondition", policyCondition);
        safety.put("policyDetail", policyDetail);
        safety.put("modelPrecision", modelInfo.modelPrecision());
        safety.put("activeVersionId", modelInfo.activeVersionId());
        safety.put("loadedVersionsCount", modelInfo.loadedVersionsCount());
        safety.put("int8ModelAvailable", modelInfo.int8ModelAvailable());
        safety.put("thresholds", thresholds);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("timestamp", timestampMs);
        out.put("isoTimestamp", Instant.ofEpochMilli(timestampMs).toString());
        out.put("sampleIntervalMs", SAMPLE_INTERVAL_MS);
        out.put("pid", pid);
        out.put("platform", System.getProperty("os.name", "Unknown"));
        out.put("cpuCores", Runtime.getRuntime().availableProcessors());
        out.put("metrics", metrics);
        out.put("sensorSources", sensorSources);
        out.put("predictive", predictive);
        out.put("safety", safety);
        return out;
    }

    Double updateAndComputeHeatingRate(long nowMs, Double cpuTempC) {
        synchronized (tempWindow) {
            if (cpuTempC == null) {
                tempWindow.clear();
                return null;
            }
            tempWindow.addLast(new TempSample(nowMs, cpuTempC));
            while (tempWindow.size() > TEMP_WINDOW_CAPACITY) {
                tempWindow.removeFirst();
            }
            long cutoff = nowMs - 6000L;
            while (tempWindow.size() > 2 && tempWindow.peekFirst().timestampMs() < cutoff) {
                tempWindow.removeFirst();
            }
            if (tempWindow.size() < 2) {
                return null;
            }
            long t0 = tempWindow.peekFirst().timestampMs();
            long tLast = tempWindow.peekLast().timestampMs();
            if (tLast - t0 < 400L) {
                return null;
            }
            double sumX = 0.0;
            double sumY = 0.0;
            int n = tempWindow.size();
            for (TempSample s : tempWindow) {
                double x = (s.timestampMs() - t0) / 1000.0;
                sumX += x;
                sumY += s.tempC();
            }
            double meanX = sumX / n;
            double meanY = sumY / n;
            double num = 0.0;
            double den = 0.0;
            for (TempSample s : tempWindow) {
                double x = (s.timestampMs() - t0) / 1000.0;
                double dx = x - meanX;
                num += dx * (s.tempC() - meanY);
                den += dx * dx;
            }
            if (den <= 1e-9) {
                return null;
            }
            return round4(num / den);
        }
    }

    public record ModelInspection(
            String activeVersionId,
            int loadedVersionsCount,
            String modelPrecision,
            boolean int8ModelAvailable,
            long activeModelFileBytes
    ) {}

    private ModelInspection inspectLoadedModels() {
        String activeId = versionManager.getCurrentVersionId();
        Collection<ModelVersion> loaded = versionManager.getLoadedVersions();
        int loadedCount = loaded != null ? loaded.size() : 0;

        boolean int8Found = false;
        if (loaded != null) {
            for (ModelVersion mv : loaded) {
                if (mv.getVersionId() != null && mv.getVersionId().toLowerCase(Locale.ROOT).contains("int8")) {
                    int8Found = true;
                    break;
                }
            }
        }
        if (!int8Found && zdtConfig.getModels() != null) {
            for (var e : zdtConfig.getModels().entrySet()) {
                String k = e.getKey() != null ? e.getKey().toLowerCase(Locale.ROOT) : "";
                String p = e.getValue() != null && e.getValue().getPath() != null
                        ? e.getValue().getPath().toLowerCase(Locale.ROOT) : "";
                if (k.contains("int8") || p.contains("int8")) {
                    int8Found = true;
                    break;
                }
            }
        }

        String precision = "N/A";
        if (activeId != null && !activeId.isBlank()) {
            precision = activeId.toLowerCase(Locale.ROOT).contains("int8") ? "INT8" : "FP32";
        } else if (loadedCount > 0) {
            precision = "FP32";
        }

        long activeFileBytes = 0L;
        if (zdtConfig.getModels() != null) {
            if (activeId != null && zdtConfig.getModels().containsKey(activeId)) {
                activeFileBytes = safeFileSize(zdtConfig.getModels().get(activeId).getPath());
            }
            if (activeFileBytes <= 0L) {
                for (ZdtConfig.ModelSpec spec : zdtConfig.getModels().values()) {
                    long sz = safeFileSize(spec != null ? spec.getPath() : null);
                    if (sz > activeFileBytes) {
                        activeFileBytes = sz;
                    }
                }
            }
        }

        return new ModelInspection(activeId, loadedCount, precision, int8Found, activeFileBytes);
    }

    private long safeFileSize(String path) {
        if (path == null || path.isBlank()) return 0L;
        try {
            Path p = Paths.get(path);
            if (Files.isRegularFile(p)) {
                return Files.size(p);
            }
        } catch (Exception ignored) {}
        return 0L;
    }

    private void runWindowsProbeLoop() {
        String psExe = resolvePowerShell();
        String encoded = buildEncodedWindowsScript(pid);
        while (running.get()) {
            Process proc = null;
            try {
                proc = new ProcessBuilder(psExe, "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded)
                        .redirectErrorStream(true)
                        .start();
                winProbeProcess = proc;

                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (running.get() && (line = reader.readLine()) != null) {
                        parseWindowsProbeLine(line.trim());
                    }
                }
                proc.waitFor(1, TimeUnit.SECONDS);
            } catch (Exception e) {
                log.debug("Windows hardware probe cycle interrupted: {}", e.getMessage());
            } finally {
                if (proc != null) {
                    proc.destroyForcibly();
                }
                winProbeProcess = null;
            }
            if (running.get()) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    void parseWindowsProbeLine(String line) {
        if (line == null || line.isEmpty() || !line.contains("|")) return;
        String[] parts = line.split("\\|", -1);
        if (parts.length < 8) return;

        Double clockMhz = parseDoubleOrNull(parts[0]);
        Double maxClockMhz = parseDoubleOrNull(parts[1]);
        String clockSrc = parts[2].isEmpty() || clockMhz == null ? "Unavailable" : parts[2];

        Double pfRaw = parseDoubleOrNull(parts[3]);
        Double pfTs = parseDoubleOrNull(parts[4]);
        Double pfFmt = parseDoubleOrNull(parts[5]);
        String pfSrc = parts[6].isEmpty() ? "Unavailable" : parts[6];

        Double pageFaultRate = null;
        if (pfRaw != null && pfTs != null) {
            Double lastRaw = prevPageFaultRaw;
            Double lastTs = prevPageFaultTs100Ns;
            if (lastRaw != null && lastTs != null && pfRaw >= lastRaw && pfTs > lastTs) {
                double dtSec = (pfTs - lastTs) * 1e-7;
                if (dtSec > 0.05) {
                    pageFaultRate = round2((pfRaw - lastRaw) / dtSec);
                }
            }
            prevPageFaultRaw = pfRaw;
            prevPageFaultTs100Ns = pfTs;
        }
        if (pageFaultRate == null && pfFmt != null && pfFmt >= 0.0) {
            pageFaultRate = round2(pfFmt);
        }
        if (pageFaultRate == null) {
            pfSrc = "Unavailable";
        }

        Long wsBytes = parseLongOrNull(parts[7]);

        if (parts.length >= 13) {
            Boolean lhmRunning = parseBooleanOrNull(parts[8]);
            Integer lhmListeningPort = parseIntOrNull(parts[9]);
            Integer lhmConfigPort = parseIntOrNull(parts[10]);
            Boolean lhmWebEnabled = parseBooleanOrNull(parts[11]);
            String cfgPath = parts[12].isEmpty() ? null : parts[12];
            latestLhmDiscovery = new LhmDiscovery(lhmRunning, lhmListeningPort, lhmConfigPort, lhmWebEnabled, cfgPath);
        }

        latestWindowsOtherSensors = new RawSensorReading(
                null, "LibreHardwareMonitor", false, "SENSOR_PROVIDER_OFFLINE",
                LHM_ENDPOINT, DEFAULT_LHM_PORT, null, null, null, null, null,
                clockMhz, maxClockMhz, clockSrc,
                pageFaultRate, pfSrc,
                wsBytes
        );
    }

    private RawSensorReading readLinuxOtherSensors() {
        Double clockMhz = null;
        Double maxClockMhz = null;
        String clockSrc = "Unavailable";
        try {
            Path curFreq = Paths.get("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq");
            if (Files.isRegularFile(curFreq)) {
                Long khz = parseLongOrNull(Files.readString(curFreq).trim());
                if (khz != null && khz > 0) {
                    clockMhz = round1(khz / 1000.0);
                    clockSrc = "cpufreq/scaling_cur_freq";
                }
            }
            Path maxFreq = Paths.get("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq");
            if (Files.isRegularFile(maxFreq)) {
                Long khz = parseLongOrNull(Files.readString(maxFreq).trim());
                if (khz != null && khz > 0) {
                    maxClockMhz = round1(khz / 1000.0);
                }
            }
            if (clockMhz == null) {
                Path cpuinfo = Paths.get("/proc/cpuinfo");
                if (Files.isRegularFile(cpuinfo)) {
                    for (String line : Files.readAllLines(cpuinfo)) {
                        if (line.startsWith("cpu MHz")) {
                            int idx = line.indexOf(':');
                            if (idx > 0) {
                                clockMhz = parseDoubleOrNull(line.substring(idx + 1).trim());
                                if (clockMhz != null) {
                                    clockMhz = round1(clockMhz);
                                    clockSrc = "/proc/cpuinfo";
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        Double pfRate = null;
        String pfSrc = "Unavailable";
        try {
            Path vmstat = Paths.get("/proc/vmstat");
            if (Files.isRegularFile(vmstat)) {
                for (String line : Files.readAllLines(vmstat)) {
                    if (line.startsWith("pgfault ")) {
                        Long count = parseLongOrNull(line.substring("pgfault ".length()).trim());
                        long nowNano = System.nanoTime();
                        if (count != null) {
                            Long prevC = prevLinuxPgFault;
                            Long prevN = prevLinuxPgFaultNano;
                            if (prevC != null && prevN != null && count >= prevC && nowNano > prevN) {
                                double dtSec = (nowNano - prevN) / 1_000_000_000.0;
                                if (dtSec > 0.05) {
                                    pfRate = round2((count - prevC) / dtSec);
                                    pfSrc = "/proc/vmstat";
                                }
                            }
                            prevLinuxPgFault = count;
                            prevLinuxPgFaultNano = nowNano;
                        }
                        break;
                    }
                }
            }
        } catch (Exception ignored) {}

        Long rssBytes = null;
        try {
            Path status = Paths.get("/proc/self/status");
            if (Files.isRegularFile(status)) {
                for (String line : Files.readAllLines(status)) {
                    if (line.startsWith("VmRSS:")) {
                        String digits = line.replaceAll("[^0-9]", "");
                        Long kb = parseLongOrNull(digits);
                        if (kb != null) rssBytes = kb * 1024L;
                        break;
                    }
                }
            }
        } catch (Exception ignored) {}

        return new RawSensorReading(null, "LibreHardwareMonitor", false, "SENSOR_PROVIDER_OFFLINE",
                LHM_ENDPOINT, DEFAULT_LHM_PORT, null, null, null, null, null,
                clockMhz, maxClockMhz, clockSrc, pfRate, pfSrc, rssBytes);
    }

    private String resolvePowerShell() {
        Path sysPs = Paths.get("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe");
        return Files.isExecutable(sysPs) ? sysPs.toString() : "powershell";
    }

    private static String buildEncodedWindowsScript(long selfPid) {
        String script = """
                $ErrorActionPreference = 'SilentlyContinue'
                $ci = [System.Globalization.CultureInfo]::InvariantCulture
                $pidSelf = __PID__
                $iter = 0
                $lhmRun = 'false'
                $lhmListen = ''
                $lhmCfgPort = ''
                $lhmWebEn = ''
                $lhmCfgPath = ''
                while ($true) {
                  $sw = [System.Diagnostics.Stopwatch]::StartNew()
                  $clk = ''
                  $maxClk = ''
                  $clkSrc = 'Unavailable'
                  try {
                    $pi = Get-CimInstance -Namespace root\\CIMV2 -ClassName Win32_PerfFormattedData_Counters_ProcessorInformation -Filter "Name='_Total'" | Select-Object -First 1
                    if ($pi -and $pi.ProcessorFrequency -gt 0) {
                      $base = [double]$pi.ProcessorFrequency
                      $perf = [double]$pi.PercentProcessorPerformance
                      $eff = if ($perf -gt 0) { $base * ($perf / 100.0) } else { $base }
                      $clk = $eff.ToString('F1', $ci)
                      $maxClk = $base.ToString('F1', $ci)
                      $clkSrc = 'ProcessorInformation'
                    }
                  } catch {}
                  if (-not $clk) {
                    try {
                      $cpu = Get-CimInstance -Namespace root\\CIMV2 -ClassName Win32_Processor | Select-Object -First 1
                      if ($cpu -and $cpu.CurrentClockSpeed -gt 0) {
                        $clk = ([double]$cpu.CurrentClockSpeed).ToString('F1', $ci)
                        if ($cpu.MaxClockSpeed -gt 0) { $maxClk = ([double]$cpu.MaxClockSpeed).ToString('F1', $ci) }
                        $clkSrc = 'Win32_Processor'
                      }
                    } catch {}
                  }

                  $pfRaw = ''
                  $pfTs = ''
                  $pfFmt = ''
                  $pfSrc = 'Unavailable'
                  try {
                    $memRaw = Get-CimInstance -Namespace root\\CIMV2 -ClassName Win32_PerfRawData_PerfOS_Memory | Select-Object -First 1
                    if ($memRaw -and $memRaw.PageFaultsPersec -ne $null -and $memRaw.Timestamp_Sys100NS) {
                      $pfRaw = ([double]$memRaw.PageFaultsPersec).ToString('F0', $ci)
                      $pfTs = ([double]$memRaw.Timestamp_Sys100NS).ToString('F0', $ci)
                      $pfSrc = 'PerfRawData_PerfOS_Memory'
                    }
                  } catch {}
                  if (-not $pfRaw) {
                    try {
                      $memFmt = Get-CimInstance -Namespace root\\CIMV2 -ClassName Win32_PerfFormattedData_PerfOS_Memory | Select-Object -First 1
                      if ($memFmt -and $memFmt.PageFaultsPersec -ne $null) {
                        $pfFmt = ([double]$memFmt.PageFaultsPersec).ToString('F1', $ci)
                        $pfSrc = 'PerfFormattedData_PerfOS_Memory'
                      }
                    } catch {}
                  }

                  $ws = ''
                  try {
                    $proc = Get-Process -Id $pidSelf -ErrorAction SilentlyContinue
                    if ($proc) { $ws = ([long]$proc.WorkingSet64).ToString($ci) }
                  } catch {}

                  if ($iter % 6 -eq 0) {
                    $lhmRun = 'false'
                    $lhmListen = ''
                    $lhmCfgPort = ''
                    $lhmWebEn = ''
                    $lhmCfgPath = ''
                    try {
                      $lhmProcs = Get-Process -Name '*LibreHardwareMonitor*' -ErrorAction SilentlyContinue
                      $cfgCandidates = @()
                      if ($lhmProcs) {
                        $lhmRun = 'true'
                        foreach ($lp in $lhmProcs) {
                          try {
                            $conn = Get-NetTCPConnection -OwningProcess $lp.Id -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
                            if ($conn -and $conn.LocalPort -gt 0) {
                              $lhmListen = ([int]$conn.LocalPort).ToString($ci)
                            }
                          } catch {}
                          try {
                            if ($lp.Path) {
                              $dir = Split-Path -Parent $lp.Path
                              $cfgCandidates += (Join-Path $dir 'LibreHardwareMonitor.config')
                            }
                          } catch {}
                        }
                      }
                      $cfgCandidates += @(
                        (Join-Path $env:APPDATA 'LibreHardwareMonitor\\LibreHardwareMonitor.config'),
                        (Join-Path $env:LOCALAPPDATA 'LibreHardwareMonitor\\LibreHardwareMonitor.config'),
                        'C:\\Program Files\\LibreHardwareMonitor\\LibreHardwareMonitor.config',
                        'C:\\Program Files (x86)\\LibreHardwareMonitor\\LibreHardwareMonitor.config',
                        (Join-Path $env:USERPROFILE 'Downloads\\LibreHardwareMonitor\\LibreHardwareMonitor.config'),
                        (Join-Path $env:USERPROFILE 'Desktop\\LibreHardwareMonitor\\LibreHardwareMonitor.config')
                      )
                      foreach ($cp in $cfgCandidates) {
                        if ($cp -and (Test-Path $cp)) {
                          $lhmCfgPath = $cp
                          try {
                            [xml]$xml = Get-Content -Path $cp -Raw
                            $pNode = $xml.configuration.appSettings.add | Where-Object { $_.key -eq 'listenerPort' } | Select-Object -First 1
                            if ($pNode -and $pNode.value) { $lhmCfgPort = $pNode.value.Trim() }
                            $wNode = $xml.configuration.appSettings.add | Where-Object { $_.key -eq 'runWebServerMenuItem' } | Select-Object -First 1
                            if ($wNode -and $wNode.value) { $lhmWebEn = $wNode.value.Trim().ToLowerInvariant() }
                          } catch {}
                          break
                        }
                      }
                    } catch {}
                  }

                  Write-Output "$clk|$maxClk|$clkSrc|$pfRaw|$pfTs|$pfFmt|$pfSrc|$ws|$lhmRun|$lhmListen|$lhmCfgPort|$lhmWebEn|$lhmCfgPath"
                  [Console]::Out.Flush()
                  $iter++
                  $rem = 500 - [int]$sw.ElapsedMilliseconds
                  if ($rem -gt 20) { Start-Sleep -Milliseconds $rem }
                }
                """.replace("__PID__", String.valueOf(selfPid));

        return Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
    }

    private static String strVal(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static Double parseDoubleOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            double v = Double.parseDouble(s.trim());
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long parseLongOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseIntOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            int v = Integer.parseInt(s.trim());
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean parseBooleanOrNull(String s) {
        if (s == null || s.isBlank()) return null;
        String lower = s.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(lower)) return Boolean.TRUE;
        if ("false".equals(lower)) return Boolean.FALSE;
        return null;
    }

    private static Double toMb(Long bytes) {
        return bytes != null ? Math.round((bytes / 1048576.0) * 10.0) / 10.0 : null;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
