package com.EDI.ZDT_HS.dashboard;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.EDI.ZDT_HS.hardware.SelfHealingService;
import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.observability.RequestTrackingFilter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import org.springframework.beans.factory.annotation.Autowired;

@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

    private static final int RING_BUFFER_CAPACITY = 60;

    public record TelemetrySample(
            long timestamp,
            Double workingSetMb,
            Double nmtCommittedMb,
            Double heapUsedMb,
            double reqPerSecTenSec,
            double p50Ms,
            double p99Ms) {}

    private final NaiveVersionManager versionManager;
    private final RequestTrackingFilter tracker;
    private final long pid = ProcessHandle.current().pid();
    private volatile SelfHealingService selfHealingService;

    private final Deque<TelemetrySample> ringBuffer = new ArrayDeque<>(RING_BUFFER_CAPACITY);
    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    private volatile long cachedWorkingSetBytes = -1;
    private volatile long cachedNmtBytes = -1;
    private volatile long lastNmtPollAt = 0;

    private ScheduledExecutorService samplerExecutor;
    private ScheduledExecutorService processProbeExecutor;

    public DashboardController(NaiveVersionManager versionManager,
                               RequestTrackingFilter tracker) {
        this.versionManager = versionManager;
        this.tracker = tracker;
    }

    @Autowired(required = false)
    public void setSelfHealingService(SelfHealingService selfHealingService) {
        this.selfHealingService = selfHealingService;
    }

    @PostConstruct
    void startBackgroundTelemetry() {
        samplerExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "dashboard-telemetry-sampler");
            t.setDaemon(true);
            return t;
        });
        processProbeExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "dashboard-process-probe");
            t.setDaemon(true);
            return t;
        });

        // Pre-warm OS working set & NMT off the HTTP thread before first client request
        processProbeExecutor.submit(this::refreshProcessMetrics);
        processProbeExecutor.scheduleWithFixedDelay(this::refreshProcessMetrics, 2, 2, TimeUnit.SECONDS);

        // Pre-warm rolling ring buffer immediately and stream ticks every 1s
        sampleAndBroadcast();
        samplerExecutor.scheduleAtFixedRate(this::sampleAndBroadcast, 1, 1, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stopBackgroundTelemetry() {
        for (SseEmitter emitter : emitters) {
            try { emitter.complete(); } catch (Exception ignored) {}
        }
        emitters.clear();
        if (samplerExecutor != null) samplerExecutor.shutdownNow();
        if (processProbeExecutor != null) processProbeExecutor.shutdownNow();
    }

    private void refreshProcessMetrics() {
        long ws = queryWorkingSet(pid);
        if (ws >= 0) cachedWorkingSetBytes = ws;
        long now = System.currentTimeMillis();
        if (now - lastNmtPollAt >= 5000 || cachedNmtBytes < 0) {
            long nmt = queryNmt(pid);
            if (nmt >= 0) cachedNmtBytes = nmt;
            lastNmtPollAt = now;
        }
    }

    private TelemetrySample recordSample(RequestTrackingFilter.Snapshot live) {
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        long heap = mem.getHeapMemoryUsage().getUsed();
        long ws = cachedWorkingSetBytes;
        long nmt = cachedNmtBytes;
        TelemetrySample sample = new TelemetrySample(
                System.currentTimeMillis(),
                ws > 0 ? Math.round((ws / 1048576.0) * 10.0) / 10.0 : null,
                nmt > 0 ? Math.round((nmt / 1048576.0) * 10.0) / 10.0 : null,
                heap > 0 ? Math.round((heap / 1048576.0) * 10.0) / 10.0 : null,
                live.reqPerSecondTenSec(),
                Math.round((live.p50Micros() / 1000.0) * 100.0) / 100.0,
                Math.round((live.p99Micros() / 1000.0) * 100.0) / 100.0
        );
        synchronized (ringBuffer) {
            if (ringBuffer.size() >= RING_BUFFER_CAPACITY) {
                ringBuffer.removeFirst();
            }
            ringBuffer.addLast(sample);
        }
        return sample;
    }

    private List<TelemetrySample> snapshotBuffer() {
        synchronized (ringBuffer) {
            return new ArrayList<>(ringBuffer);
        }
    }

    private void sampleAndBroadcast() {
        try {
            RequestTrackingFilter.Snapshot live = tracker.snapshot();
            TelemetrySample sample = recordSample(live);
            if (emitters.isEmpty()) return;

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("state", state());
            payload.put("live", live);
            payload.put("sample", sample);

            for (SseEmitter emitter : emitters) {
                try {
                    emitter.send(SseEmitter.event().name("tick").data(payload));
                } catch (Exception ex) {
                    emitters.remove(emitter);
                    try { emitter.complete(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentVersion", versionManager.getCurrentVersionId());
        out.put("pid", pid);

        List<Map<String, Object>> versions = new ArrayList<>();
        for (ModelVersion v : versionManager.getLoadedVersions()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", v.getVersionId());
            row.put("instance", v.getInstanceId().substring(0, Math.min(8, v.getInstanceId().length())));
            row.put("activeRequests", v.getActiveRequestCount());
            row.put("markedForEviction", v.isMarkedForEviction());
            row.put("alive", v.isAlive());
            row.put("state", v.getState().name());
            versions.add(row);
        }
        out.put("versions", versions);

        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        out.put("heapUsed", mem.getHeapMemoryUsage().getUsed());
        out.put("heapMax", mem.getHeapMemoryUsage().getMax());
        out.put("nonHeapUsed", mem.getNonHeapMemoryUsage().getUsed());

        Map<String, Double> counters = new LinkedHashMap<>();
        counters.put("load", counterValue("model.load.count"));
        counters.put("swap", counterValue("model.swap.count"));
        counters.put("evict", counterValue("model.evict.count"));
        counters.put("forced", counterValue("model.forced.evict.count"));
        counters.put("quarantined", counterValue("model.quarantined.count"));
        out.put("counters", counters);

        // Non-blocking volatile reads updated off-thread
        out.put("workingSetBytes", cachedWorkingSetBytes);
        out.put("nmtCommittedBytes", cachedNmtBytes);
        out.put("effectiveDrainDeadlineMs", versionManager.getEffectiveDrainDeadlineMs());
        out.put("cpuClockRatio", versionManager.getCurrentClockRatio());

        SelfHealingService sh = this.selfHealingService;
        if (sh != null) {
            out.put("selfHealing", sh.statusReport());
        }

        return out;
    }

    @GetMapping("/live")
    public RequestTrackingFilter.Snapshot live() {
        return tracker.snapshot();
    }

    @GetMapping("/buffer")
    public List<TelemetrySample> buffer() {
        return snapshotBuffer();
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> {
            emitters.remove(emitter);
            emitter.complete();
        });
        emitter.onError(e -> emitters.remove(emitter));

        try {
            Map<String, Object> initPayload = new LinkedHashMap<>();
            initPayload.put("state", state());
            initPayload.put("live", tracker.snapshot());
            initPayload.put("memBuffer", snapshotBuffer());
            emitter.send(SseEmitter.event().name("init").data(initPayload));
        } catch (Exception ex) {
            emitters.remove(emitter);
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    private double counterValue(String name) {
        try {
            var meters = Metrics.globalRegistry.find(name).counters();
            for (Counter c : meters) return c.count();
        } catch (Exception ignored) {}
        return 0.0;
    }

    private String resolvePowerShell() {
        Path sysPs = Paths.get("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe");
        return Files.isExecutable(sysPs) ? sysPs.toString() : "powershell";
    }

    private String resolveJcmd() {
        String javaHome = System.getProperty("java.home");
        if (javaHome != null) {
            boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
            Path binJcmd = Paths.get(javaHome, "bin", isWin ? "jcmd.exe" : "jcmd");
            if (Files.isExecutable(binJcmd)) {
                return binJcmd.toString();
            }
        }
        return "jcmd";
    }

    private long queryWorkingSet(long pid) {
        try {
            Process p = new ProcessBuilder(
                    resolvePowerShell(), "-NoProfile", "-Command",
                    "(Get-Process -Id " + pid + " -ErrorAction SilentlyContinue).WorkingSet64")
                    .redirectErrorStream(true).start();
            if (!p.waitFor(3, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1; }
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    line = line.trim();
                    if (!line.isEmpty() && line.chars().allMatch(Character::isDigit)) {
                        return Long.parseLong(line);
                    }
                }
                return -1;
            }
        } catch (Exception e) {
            return -1;
        }
    }

    private static final Pattern NMT_TOTAL =
            Pattern.compile("Total:.*committed=(\\d+)KB");

    private long queryNmt(long pid) {
        try {
            Process p = new ProcessBuilder(
                    resolveJcmd(), String.valueOf(pid), "VM.native_memory", "summary")
                    .redirectErrorStream(true).start();
            if (!p.waitFor(3, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1; }
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = NMT_TOTAL.matcher(line);
                    if (m.find()) {
                        return Long.parseLong(m.group(1)) * 1024L;
                    }
                }
            }
        } catch (Exception e) {
            return -1;
        }
        return -1;
    }
}