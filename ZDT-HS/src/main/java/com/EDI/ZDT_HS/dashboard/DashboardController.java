package com.EDI.ZDT_HS.dashboard;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.EDI.ZDT_HS.lifecycle.ModelVersion;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.observability.RequestTrackingFilter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;

@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

    private final NaiveVersionManager versionManager;
    private final RequestTrackingFilter tracker;

    public DashboardController(NaiveVersionManager versionManager,
                               RequestTrackingFilter tracker) {
        this.versionManager = versionManager;
        this.tracker = tracker;
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentVersion", versionManager.getCurrentVersionId());

        long pid = ProcessHandle.current().pid();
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

        out.put("workingSetBytes", cachedWorkingSet(pid));
        out.put("nmtCommittedBytes", cachedNmt(pid));

        return out;
    }

    @GetMapping("/live")
    public RequestTrackingFilter.Snapshot live() {
        return tracker.snapshot();
    }

    private double counterValue(String name) {
        try {
            var meters = Metrics.globalRegistry.find(name).counters();
            for (Counter c : meters) return c.count();
        } catch (Exception ignored) {}
        return 0.0;
    }

    // -------- working set via PowerShell, cached --------

    private long lastWorkingSet = -1;
    private long lastWorkingSetAt = 0;

    private long cachedWorkingSet(long pid) {
        long now = System.currentTimeMillis();
        if (now - lastWorkingSetAt < 2000 && lastWorkingSet >= 0) return lastWorkingSet;
        lastWorkingSet = queryWorkingSet(pid);
        lastWorkingSetAt = now;
        return lastWorkingSet;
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

    // -------- NMT committed, cached --------

    private static final Pattern NMT_TOTAL =
            Pattern.compile("Total:.*committed=(\\d+)KB");

    private long lastNmt = -1;
    private long lastNmtAt = 0;

    private long cachedNmt(long pid) {
        long now = System.currentTimeMillis();
        if (now - lastNmtAt < 5000 && lastNmt >= 0) return lastNmt;
        lastNmt = queryNmt(pid);
        lastNmtAt = now;
        return lastNmt;
    }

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