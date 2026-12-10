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

    public Model getModel() { return model; }
    public void setModel(Model model) { this.model = model; }

    public Inference getInference() { return inference; }
    public void setInference(Inference inference) { this.inference = inference; }

    public Map<String, ModelSpec> getModels() { return models; }
    public void setModels(Map<String, ModelSpec> models) { this.models = models; }

    public Cors getCors() { return cors; }
    public void setCors(Cors cors) { this.cors = cors; }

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
}