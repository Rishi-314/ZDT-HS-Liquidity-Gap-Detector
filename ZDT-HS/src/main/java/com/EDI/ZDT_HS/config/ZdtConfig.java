package com.EDI.ZDT_HS.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "zdt")
public class ZdtConfig {

    private Model model = new Model();
    private Inference inference = new Inference();
    private Map<String, ModelSpec> models = new LinkedHashMap<>();
    private Cors cors = new Cors();
    private Hardware hardware = new Hardware();

    public Model getModel() { return model; }
    public void setModel(Model model) { this.model = model; }

    public Inference getInference() { return inference; }
    public void setInference(Inference inference) { this.inference = inference; }

    public Map<String, ModelSpec> getModels() { return models; }
    public void setModels(Map<String, ModelSpec> models) { this.models = models; }

    public Cors getCors() { return cors; }
    public void setCors(Cors cors) { this.cors = cors; }

    public Hardware getHardware() { return hardware; }
    public void setHardware(Hardware hardware) { this.hardware = hardware; }

    public static class Model {
        private long drainDeadlineMs = 5000L;
        private long watchdogIntervalMs = 500L;
        private int maxInputFloats = 1_000_000;
        private long maxRequestBytes = 20L * 1024 * 1024;

        public long getDrainDeadlineMs() { return drainDeadlineMs; }
        public void setDrainDeadlineMs(long v) { this.drainDeadlineMs = v; }

        public long getWatchdogIntervalMs() { return watchdogIntervalMs; }
        public void setWatchdogIntervalMs(long v) { this.watchdogIntervalMs = v; }

        public int getMaxInputFloats() { return maxInputFloats; }
        public void setMaxInputFloats(int v) { this.maxInputFloats = v; }

        public long getMaxRequestBytes() { return maxRequestBytes; }
        public void setMaxRequestBytes(long v) { this.maxRequestBytes = v; }
    }

    public static class Inference {
        private long requestTimeoutMs = 30000L;

        public long getRequestTimeoutMs() { return requestTimeoutMs; }
        public void setRequestTimeoutMs(long v) { this.requestTimeoutMs = v; }
    }

    public static class ModelSpec {
        private String path;

        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
    }

    public static class Cors {
        private String allowedOrigins = "*";

        public String getAllowedOrigins() { return allowedOrigins; }
        public void setAllowedOrigins(String allowedOrigins) { this.allowedOrigins = allowedOrigins; }
    }

    public static class Hardware {
        private String lhmUrl = "";
        private boolean gateEnabled = true;
        private boolean failClosedOnOfflineSensor = false;
        private boolean selfHealingEnabled = true;
        private double normalAdmissionMaxTempC = 80.0;
        private double selfHealingTriggerTempC = 78.0;
        private double restoreFp32BelowTempC = 68.0;
        private String int8FallbackVersionId = "v1-int8";
        private String liquidityInt8VersionId = "liquidity-tcn-int8";
        private long healingCooldownMs = 3000L;
        private long minDrainDeadlineMs = 2000L;
        private long maxDrainDeadlineMs = 20000L;

        public String getLhmUrl() { return lhmUrl; }
        public void setLhmUrl(String lhmUrl) { this.lhmUrl = lhmUrl; }

        public boolean isGateEnabled() { return gateEnabled; }
        public void setGateEnabled(boolean gateEnabled) { this.gateEnabled = gateEnabled; }

        public boolean isFailClosedOnOfflineSensor() { return failClosedOnOfflineSensor; }
        public void setFailClosedOnOfflineSensor(boolean failClosedOnOfflineSensor) { this.failClosedOnOfflineSensor = failClosedOnOfflineSensor; }

        public boolean isSelfHealingEnabled() { return selfHealingEnabled; }
        public void setSelfHealingEnabled(boolean selfHealingEnabled) { this.selfHealingEnabled = selfHealingEnabled; }

        public double getNormalAdmissionMaxTempC() { return normalAdmissionMaxTempC; }
        public void setNormalAdmissionMaxTempC(double normalAdmissionMaxTempC) { this.normalAdmissionMaxTempC = normalAdmissionMaxTempC; }

        public double getSelfHealingTriggerTempC() { return selfHealingTriggerTempC; }
        public void setSelfHealingTriggerTempC(double selfHealingTriggerTempC) { this.selfHealingTriggerTempC = selfHealingTriggerTempC; }

        public double getRestoreFp32BelowTempC() { return restoreFp32BelowTempC; }
        public void setRestoreFp32BelowTempC(double restoreFp32BelowTempC) { this.restoreFp32BelowTempC = restoreFp32BelowTempC; }

        public String getInt8FallbackVersionId() { return int8FallbackVersionId; }
        public void setInt8FallbackVersionId(String int8FallbackVersionId) { this.int8FallbackVersionId = int8FallbackVersionId; }

        public String getLiquidityInt8VersionId() { return liquidityInt8VersionId; }
        public void setLiquidityInt8VersionId(String liquidityInt8VersionId) { this.liquidityInt8VersionId = liquidityInt8VersionId; }

        public long getHealingCooldownMs() { return healingCooldownMs; }
        public void setHealingCooldownMs(long healingCooldownMs) { this.healingCooldownMs = healingCooldownMs; }

        public long getMinDrainDeadlineMs() { return minDrainDeadlineMs; }
        public void setMinDrainDeadlineMs(long minDrainDeadlineMs) { this.minDrainDeadlineMs = minDrainDeadlineMs; }

        public long getMaxDrainDeadlineMs() { return maxDrainDeadlineMs; }
        public void setMaxDrainDeadlineMs(long maxDrainDeadlineMs) { this.maxDrainDeadlineMs = maxDrainDeadlineMs; }
    }
}