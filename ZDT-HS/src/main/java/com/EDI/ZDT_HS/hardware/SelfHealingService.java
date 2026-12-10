package com.EDI.ZDT_HS.hardware;

import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.domain.GovernedVersionEntity;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.liquidity.LiquidityMonitorService;
import com.EDI.ZDT_HS.repository.GovernedVersionRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Autonomous Self-Healing Controller:
 * - Triggers automatic INT8 fallback when CPU temperature >= 78°C,
 *   predicted post-swap peak >= 80°C, or dual-session RAM is insufficient.
 * - Holds INT8 in the 68°C–78°C hysteresis band to avoid thrashing.
 * - Restores the original FP32 model automatically when CPU temperature < 68°C
 *   and RAM headroom is sufficient.
 */
@Service
public class SelfHealingService implements HardwareMonitoringService.SelfHealingStatusProvider {

    private static final Logger log = LoggerFactory.getLogger(SelfHealingService.class);
    private static final int MAX_EVENTS = 50;

    public record HealingEvent(
            long timestampMs,
            String isoTimestamp,
            String action,
            String fromVersion,
            String toVersion,
            Double cpuTempC,
            Boolean ramSufficient,
            String reason
    ) {}

    private final HardwareMonitoringService hardwareService;
    private final NaiveVersionManager versionManager;
    private final LiquidityMonitorService liquidityService;
    private final GovernedVersionRepository governedRepo;
    private final AuditWriter auditWriter;
    private final ZdtConfig zdtConfig;

    private final Consumer<Map<String, Object>> telemetryListener = this::onTelemetry;
    private final Deque<HealingEvent> eventHistory = new ArrayDeque<>(MAX_EVENTS);
    private final Object transitionLock = new Object();

    private volatile boolean fallbackActive = false;
    private volatile String restoreTargetVersionId = null;
    private volatile String activeFallbackVersionId = null;
    private volatile long lastTransitionAtMs = 0L;
    private volatile String lastEventSummary = null;
    private volatile Long lastEventAtMs = null;

    public SelfHealingService(HardwareMonitoringService hardwareService,
                              NaiveVersionManager versionManager,
                              LiquidityMonitorService liquidityService,
                              GovernedVersionRepository governedRepo,
                              AuditWriter auditWriter,
                              ZdtConfig zdtConfig) {
        this.hardwareService = hardwareService;
        this.versionManager = versionManager;
        this.liquidityService = liquidityService;
        this.governedRepo = governedRepo;
        this.auditWriter = auditWriter;
        this.zdtConfig = zdtConfig;
    }

    @PostConstruct
    void init() {
        hardwareService.setSelfHealingStatusProvider(this);
        hardwareService.addTelemetryListener(telemetryListener);
    }

    @PreDestroy
    void shutdown() {
        hardwareService.removeTelemetryListener(telemetryListener);
        hardwareService.setSelfHealingStatusProvider(null);
    }

    @SuppressWarnings("unchecked")
    public void onTelemetry(Map<String, Object> snapshot) {
        if (snapshot == null || zdtConfig.getHardware() == null || !zdtConfig.getHardware().isSelfHealingEnabled()) {
            return;
        }
        Map<String, Object> metrics = (Map<String, Object>) snapshot.get("metrics");
        Map<String, Object> predictive = (Map<String, Object>) snapshot.get("predictive");
        if (metrics == null || predictive == null) return;

        Double cpuTempC = toDouble(metrics.get("cpuTempC"));
        Double predictedPeak = toDouble(predictive.get("predictedPostSwapPeakTempC"));
        Boolean ramSufficient = predictive.get("ramSufficient") instanceof Boolean b ? b : null;

        evaluatePolicy(cpuTempC, predictedPeak, ramSufficient);
    }

    public void evaluatePolicy(Double cpuTempC, Double predictedPeakC, Boolean ramSufficient) {
        if (zdtConfig.getHardware() == null || !zdtConfig.getHardware().isSelfHealingEnabled()) {
            return;
        }

        double triggerTemp = zdtConfig.getHardware().getSelfHealingTriggerTempC();
        double admissionMaxTemp = zdtConfig.getHardware().getNormalAdmissionMaxTempC();
        double restoreTemp = zdtConfig.getHardware().getRestoreFp32BelowTempC();
        long cooldownMs = zdtConfig.getHardware().getHealingCooldownMs();

        boolean thermalTrigger = cpuTempC != null
                && (cpuTempC >= triggerTemp || (predictedPeakC != null && predictedPeakC >= admissionMaxTemp));
        boolean ramTrigger = Boolean.FALSE.equals(ramSufficient);

        synchronized (transitionLock) {
            long now = System.currentTimeMillis();
            if (cooldownMs > 0 && lastTransitionAtMs > 0 && (now - lastTransitionAtMs) < cooldownMs) {
                return;
            }

            if ((thermalTrigger || ramTrigger) && !fallbackActive) {
                triggerInt8Fallback(cpuTempC, predictedPeakC, ramSufficient, thermalTrigger, ramTrigger);
            } else if (fallbackActive
                    && cpuTempC != null && cpuTempC < restoreTemp
                    && (predictedPeakC == null || predictedPeakC < admissionMaxTemp)
                    && Boolean.TRUE.equals(ramSufficient)) {
                restoreFp32Model(cpuTempC, ramSufficient);
            }
        }
    }

    private void triggerInt8Fallback(Double cpuTempC, Double predictedPeakC, Boolean ramSufficient,
                                     boolean thermalTrigger, boolean ramTrigger) {
        String int8Id = resolveInt8VersionId();
        if (int8Id == null) {
            log.warn("Self-healing triggered (temp={}°C, ramSufficient={}) but no INT8 fallback model is available",
                    cpuTempC, ramSufficient);
            return;
        }

        String int8Path = resolveModelPath(int8Id);
        if (int8Path == null) {
            log.warn("Cannot resolve model file path for INT8 fallback {}", int8Id);
            return;
        }

        String currentId = versionManager.getCurrentVersionId();
        if (currentId != null && !currentId.toLowerCase(Locale.ROOT).contains("int8")) {
            restoreTargetVersionId = currentId;
        } else if (restoreTargetVersionId == null) {
            restoreTargetVersionId = resolveDefaultFp32VersionId(int8Id);
        }

        String reason = buildTriggerReason(cpuTempC, predictedPeakC, ramSufficient, thermalTrigger, ramTrigger);
        try {
            if (!int8Id.equals(currentId)) {
                versionManager.ensureLoaded(int8Id, int8Path);
                versionManager.swapToSelfHealing(int8Id, "SELF_HEALING_INT8");
            }
            String liqInt8Id = zdtConfig.getHardware().getLiquidityInt8VersionId();
            if (liqInt8Id != null && !liqInt8Id.isBlank()) {
                String liqPath = resolveModelPath(liqInt8Id);
                if (liqPath != null) {
                    versionManager.ensureLoaded(liqInt8Id, liqPath);
                }
                liquidityService.setThermalFallback(true, liqInt8Id, reason);
            }

            fallbackActive = true;
            activeFallbackVersionId = int8Id;
            lastTransitionAtMs = System.currentTimeMillis();

            String summary = String.format(Locale.US,
                    "INT8 fallback activated: %s -> %s (%s)",
                    restoreTargetVersionId != null ? restoreTargetVersionId : "none", int8Id, reason);
            lastEventSummary = summary;
            lastEventAtMs = lastTransitionAtMs;

            recordEvent(new HealingEvent(lastTransitionAtMs, Instant.ofEpochMilli(lastTransitionAtMs).toString(),
                    "INT8_FALLBACK", restoreTargetVersionId, int8Id, cpuTempC, ramSufficient, reason));

            Map<String, Object> auditPayload = new LinkedHashMap<>();
            auditPayload.put("fromVersion", restoreTargetVersionId != null ? restoreTargetVersionId : "");
            auditPayload.put("toVersion", int8Id);
            auditPayload.put("reason", reason);
            if (cpuTempC != null) auditPayload.put("cpuTempC", cpuTempC);
            if (ramSufficient != null) auditPayload.put("ramSufficient", ramSufficient);
            auditWriter.append("SELF_HEALING_INT8_FALLBACK", int8Id, "system:self-healing", auditPayload);

            log.warn("Autonomous Self-Healing: {}", summary);
        } catch (Exception e) {
            log.error("Failed executing INT8 self-healing fallback to {}: {}", int8Id, e.getMessage(), e);
        }
    }

    private void restoreFp32Model(Double cpuTempC, Boolean ramSufficient) {
        String targetFp32 = restoreTargetVersionId != null
                ? restoreTargetVersionId
                : resolveDefaultFp32VersionId(activeFallbackVersionId);
        if (targetFp32 == null) {
            log.warn("FP32 restoration criteria met (< 68°C) but no target FP32 version ID recorded");
            return;
        }
        String targetPath = resolveModelPath(targetFp32);
        if (targetPath == null) {
            log.warn("Cannot resolve model path for FP32 restoration target {}", targetFp32);
            return;
        }

        String fromInt8 = versionManager.getCurrentVersionId();
        String reason = String.format(Locale.US,
                "CPU temperature cooled to %.1f°C (< %.1f°C) and RAM headroom sufficient",
                cpuTempC, zdtConfig.getHardware().getRestoreFp32BelowTempC());

        try {
            versionManager.ensureLoaded(targetFp32, targetPath);
            versionManager.swapTo(targetFp32);
            liquidityService.setThermalFallback(false, null, reason);

            fallbackActive = false;
            lastTransitionAtMs = System.currentTimeMillis();

            String summary = String.format(Locale.US,
                    "FP32 restored: %s -> %s (%s)",
                    fromInt8 != null ? fromInt8 : activeFallbackVersionId, targetFp32, reason);
            lastEventSummary = summary;
            lastEventAtMs = lastTransitionAtMs;

            recordEvent(new HealingEvent(lastTransitionAtMs, Instant.ofEpochMilli(lastTransitionAtMs).toString(),
                    "FP32_RESTORE", fromInt8, targetFp32, cpuTempC, ramSufficient, reason));

            auditWriter.append("SELF_HEALING_FP32_RESTORED", targetFp32, "system:self-healing", Map.of(
                    "fromVersion", fromInt8 != null ? fromInt8 : "",
                    "toVersion", targetFp32,
                    "cpuTempC", cpuTempC,
                    "reason", reason
            ));

            log.info("Autonomous Self-Healing: {}", summary);
        } catch (Exception e) {
            log.error("Failed restoring FP32 model {}: {}", targetFp32, e.getMessage(), e);
        }
    }

    @Override
    public HardwareMonitoringService.SelfHealingStatusView currentStatus(
            Double cpuTempC, Boolean ramSufficient, Double predictedPeakTempC,
            boolean tempProviderOnline, boolean int8Available) {

        if (zdtConfig.getHardware() == null || !zdtConfig.getHardware().isSelfHealingEnabled()) {
            return new HardwareMonitoringService.SelfHealingStatusView(
                    "DISABLED", "DISABLED", false, restoreTargetVersionId, activeFallbackVersionId,
                    lastEventSummary, lastEventAtMs, "Self-healing disabled via configuration.");
        }

        if (!int8Available && resolveInt8VersionId() == null) {
            return new HardwareMonitoringService.SelfHealingStatusView(
                    "NO_INT8_MODEL", "STANDBY", false, restoreTargetVersionId, null,
                    lastEventSummary, lastEventAtMs, "No INT8 fallback model registered.");
        }

        double triggerTemp = zdtConfig.getHardware().getSelfHealingTriggerTempC();
        double restoreTemp = zdtConfig.getHardware().getRestoreFp32BelowTempC();

        if (fallbackActive) {
            String recStatus;
            String detail;
            if (cpuTempC == null) {
                recStatus = "AWAITING_SENSOR";
                detail = "INT8 fallback active (" + activeFallbackVersionId + "); awaiting thermal sensor to verify < " + restoreTemp + "°C for FP32 restoration.";
            } else if (cpuTempC < restoreTemp && Boolean.TRUE.equals(ramSufficient)) {
                recStatus = "RESTORING_FP32";
                detail = String.format(Locale.US, "Temp %.1f°C < %.1f°C with sufficient RAM; restoring FP32 (%s).",
                        cpuTempC, restoreTemp, restoreTargetVersionId);
            } else if (cpuTempC >= triggerTemp || Boolean.FALSE.equals(ramSufficient)) {
                recStatus = "COOLING_REQUIRED";
                detail = String.format(Locale.US, "INT8 fallback active (%s -> %s); cooling below %.1f°C & sufficient RAM required before FP32 restoration.",
                        restoreTargetVersionId, activeFallbackVersionId, restoreTemp);
            } else {
                recStatus = "HYSTERESIS_HOLD";
                detail = String.format(Locale.US, "INT8 fallback held in %.1f°C–%.1f°C hysteresis band (current %.1f°C); FP32 restores below %.1f°C.",
                        restoreTemp, triggerTemp, cpuTempC, restoreTemp);
            }
            return new HardwareMonitoringService.SelfHealingStatusView(
                    "ACTIVE_INT8_FALLBACK", recStatus, true,
                    restoreTargetVersionId, activeFallbackVersionId,
                    lastEventSummary, lastEventAtMs, detail);
        }

        String shStatus = (cpuTempC == null && !tempProviderOnline) ? "ARMED_RAM_ONLY" : "MONITORING";
        String recStatus = (cpuTempC != null && cpuTempC < restoreTemp && Boolean.TRUE.equals(ramSufficient))
                ? "FP32_NOMINAL"
                : "STANDBY";
        String detail = null;
        if (cpuTempC != null && cpuTempC < restoreTemp && Boolean.TRUE.equals(ramSufficient)) {
            detail = String.format(Locale.US, "Nominal FP32 operation (%.1f°C < %.1f°C); autonomous INT8 fallback armed at >= %.1f°C or low RAM.",
                    cpuTempC, restoreTemp, triggerTemp);
        } else if (cpuTempC != null && cpuTempC < triggerTemp && Boolean.TRUE.equals(ramSufficient)) {
            detail = String.format(Locale.US, "Hysteresis band (%.1f°C in %.1f°C–%.1f°C); FP32 active, INT8 fallback arms at >= %.1f°C.",
                    cpuTempC, restoreTemp, triggerTemp, triggerTemp);
        }

        return new HardwareMonitoringService.SelfHealingStatusView(
                shStatus, recStatus, false,
                restoreTargetVersionId, resolveInt8VersionId(),
                lastEventSummary, lastEventAtMs, detail);
    }

    public Map<String, Object> statusReport() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", zdtConfig.getHardware() != null && zdtConfig.getHardware().isSelfHealingEnabled());
        out.put("fallbackActive", fallbackActive);
        out.put("currentVersionId", versionManager.getCurrentVersionId());
        out.put("restoreTargetVersionId", restoreTargetVersionId);
        out.put("activeFallbackVersionId", activeFallbackVersionId);
        out.put("configuredInt8Fallback", zdtConfig.getHardware() != null ? zdtConfig.getHardware().getInt8FallbackVersionId() : null);
        out.put("liquidityFallbackActive", liquidityService.isThermalFallbackActive());
        out.put("liquidityFallbackVersionId", liquidityService.getThermalFallbackVersionId());
        out.put("lastEventSummary", lastEventSummary);
        out.put("lastEventAtMs", lastEventAtMs);
        out.put("history", getHealingHistory());
        return out;
    }

    public List<HealingEvent> getHealingHistory() {
        synchronized (eventHistory) {
            return new ArrayList<>(eventHistory);
        }
    }

    private void recordEvent(HealingEvent ev) {
        synchronized (eventHistory) {
            if (eventHistory.size() >= MAX_EVENTS) {
                eventHistory.removeFirst();
            }
            eventHistory.addLast(ev);
        }
    }

    private String resolveInt8VersionId() {
        if (zdtConfig.getHardware() != null) {
            String configured = zdtConfig.getHardware().getInt8FallbackVersionId();
            if (configured != null && !configured.isBlank() && resolveModelPath(configured) != null) {
                return configured;
            }
        }
        for (ModelVersion mv : versionManager.getLoadedVersions()) {
            if (mv.getVersionId() != null && mv.getVersionId().toLowerCase(Locale.ROOT).contains("int8")
                    && !mv.getVersionId().toLowerCase(Locale.ROOT).startsWith("liquidity-")) {
                return mv.getVersionId();
            }
        }
        if (zdtConfig.getModels() != null) {
            for (String key : zdtConfig.getModels().keySet()) {
                if (key.toLowerCase(Locale.ROOT).contains("int8")
                        && !key.toLowerCase(Locale.ROOT).startsWith("liquidity-")) {
                    return key;
                }
            }
        }
        return null;
    }

    private String resolveDefaultFp32VersionId(String excludingId) {
        if (zdtConfig.getModels() != null) {
            for (String key : zdtConfig.getModels().keySet()) {
                if (!key.equals(excludingId)
                        && !key.toLowerCase(Locale.ROOT).contains("int8")
                        && !key.toLowerCase(Locale.ROOT).startsWith("liquidity-")) {
                    return key;
                }
            }
        }
        return null;
    }

    private String resolveModelPath(String versionId) {
        if (versionId == null) return null;
        if (zdtConfig.getModels() != null && zdtConfig.getModels().containsKey(versionId)) {
            String p = zdtConfig.getModels().get(versionId).getPath();
            if (p != null && !p.isBlank()) return p;
        }
        for (ModelVersion mv : versionManager.getLoadedVersions()) {
            if (versionId.equals(mv.getVersionId()) && mv.getModelPath() != null && !mv.getModelPath().isBlank()) {
                return mv.getModelPath();
            }
        }
        GovernedVersionEntity gov = governedRepo.findById(versionId).orElse(null);
        return gov != null ? gov.getSourcePath() : null;
    }

    private String buildTriggerReason(Double cpuTempC, Double predictedPeakC, Boolean ramSufficient,
                                      boolean thermalTrigger, boolean ramTrigger) {
        List<String> parts = new ArrayList<>();
        if (thermalTrigger && cpuTempC != null) {
            parts.add(String.format(Locale.US, "CPU %.1f°C (predicted peak %.1f°C)",
                    cpuTempC, predictedPeakC != null ? predictedPeakC : cpuTempC));
        }
        if (ramTrigger) {
            parts.add("Insufficient dual-session RAM headroom");
        }
        return parts.isEmpty() ? "Thermal/RAM safety threshold exceeded" : String.join(" & ", parts);
    }

    private static Double toDouble(Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }
}
