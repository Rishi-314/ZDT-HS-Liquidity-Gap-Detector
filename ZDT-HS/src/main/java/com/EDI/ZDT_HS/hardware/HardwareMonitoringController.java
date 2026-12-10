package com.EDI.ZDT_HS.hardware;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/hardware")
public class HardwareMonitoringController {

    private final HardwareMonitoringService service;
    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private ScheduledExecutorService broadcastExecutor;
    private volatile SelfHealingService selfHealingService;
    private volatile NaiveVersionManager versionManager;

    public HardwareMonitoringController(HardwareMonitoringService service) {
        this.service = service;
    }

    @Autowired(required = false)
    void setOptionalServices(SelfHealingService selfHealingService, NaiveVersionManager versionManager) {
        this.selfHealingService = selfHealingService;
        this.versionManager = versionManager;
    }

    @PostConstruct
    void startBroadcast() {
        broadcastExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "hardware-sse-broadcaster");
            t.setDaemon(true);
            return t;
        });
        broadcastExecutor.scheduleAtFixedRate(
                this::broadcastTick,
                HardwareMonitoringService.SAMPLE_INTERVAL_MS,
                HardwareMonitoringService.SAMPLE_INTERVAL_MS,
                TimeUnit.MILLISECONDS
        );
    }

    @PreDestroy
    void stopBroadcast() {
        for (SseEmitter emitter : emitters) {
            try { emitter.complete(); } catch (Exception ignored) {}
        }
        emitters.clear();
        if (broadcastExecutor != null) {
            broadcastExecutor.shutdownNow();
        }
    }

    @GetMapping("/metrics")
    public Map<String, Object> metrics() {
        return service.currentSnapshot(true);
    }

    @GetMapping("/history")
    public List<HardwareMonitoringService.HistoryPoint> history() {
        return service.snapshotHistory();
    }

    @GetMapping("/self-healing")
    public Map<String, Object> selfHealing() {
        if (selfHealingService != null) {
            return selfHealingService.statusReport();
        }
        return Map.of("enabled", false, "fallbackActive", false, "history", List.of());
    }

    @GetMapping("/gates")
    public Object gates(@RequestParam(required = false) String versionId) {
        if (versionManager == null) {
            return Map.of("error", "versionManager unavailable");
        }
        if (versionId != null && !versionId.isBlank()) {
            return versionManager.evaluateThreeGates(versionId);
        }
        return versionManager.getLoadedVersions().stream()
                .map(v -> versionManager.evaluateThreeGates(v.getVersionId()))
                .toList();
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
            emitter.send(SseEmitter.event().name("init").data(service.currentSnapshot(true)));
        } catch (Exception ex) {
            emitters.remove(emitter);
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    private void broadcastTick() {
        if (emitters.isEmpty()) return;
        Map<String, Object> payload = service.currentSnapshot(false);
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("tick").data(payload));
            } catch (Exception ex) {
                emitters.remove(emitter);
                try { emitter.complete(); } catch (Exception ignored) {}
            }
        }
    }
}
