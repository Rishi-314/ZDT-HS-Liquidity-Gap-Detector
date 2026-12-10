package com.EDI.ZDT_HS.liquidity;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/liquidity")
public class LiquidityController {

    private final LiquidityMonitorService service;
    private final CopyOnWriteArrayList<SseEmitter> monitorEmitters = new CopyOnWriteArrayList<>();
    private final Runnable stateListener = this::broadcastMonitorState;
    private ScheduledExecutorService heartbeatExecutor;

    public LiquidityController(LiquidityMonitorService service) {
        this.service = service;
    }

    @PostConstruct
    void initStream() {
        service.addStateListener(stateListener);
        heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "liquidity-sse-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeatExecutor.scheduleWithFixedDelay(this::broadcastMonitorState, 3, 3, TimeUnit.SECONDS);
    }

    @PreDestroy
    void destroyStream() {
        service.removeStateListener(stateListener);
        for (SseEmitter emitter : monitorEmitters) {
            try { emitter.complete(); } catch (Exception ignored) {}
        }
        monitorEmitters.clear();
        if (heartbeatExecutor != null) heartbeatExecutor.shutdownNow();
    }

    private void broadcastMonitorState() {
        if (monitorEmitters.isEmpty()) return;
        Map<String, Object> snapshot = service.monitorSnapshot();
        for (SseEmitter emitter : monitorEmitters) {
            try {
                emitter.send(SseEmitter.event().name("state").data(snapshot));
            } catch (Exception ex) {
                monitorEmitters.remove(emitter);
                try { emitter.complete(); } catch (Exception ignored) {}
            }
        }
    }

    @PostMapping("/detect")
    public Map<String, Object> detect(@RequestBody(required = false) DetectRequest request) throws Exception {
        DetectRequest req = request != null ? request : new DetectRequest(null, true, null, null, null, null, null);
        boolean sequential = req.sequential() == null || req.sequential();
        return service.detect(
                req.sampleIndex(),
                sequential,
                req.bidPrice1(),
                req.askPrice1(),
                req.bidVol1(),
                req.askVol1(),
                req.scenario()
        );
    }

    @GetMapping("/compare")
    public Map<String, Object> compareGet(@RequestParam(required = false) Integer sampleIndex,
                                          @RequestParam(defaultValue = "true") boolean ingestNew) throws Exception {
        return service.compareAll(sampleIndex, ingestNew);
    }

    @PostMapping("/compare")
    public Map<String, Object> comparePost(@RequestBody(required = false) CompareRequest request) throws Exception {
        Integer idx = request != null ? request.sampleIndex() : null;
        boolean ingest = request == null || request.ingestNew() == null || request.ingestNew();
        return service.compareAll(idx, ingest);
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return service.status();
    }

    @GetMapping("/history")
    public Map<String, Object> history(@RequestParam(defaultValue = "25") int limit) {
        return service.history(limit);
    }

    @PostMapping("/clear")
    public Map<String, Object> clear() {
        service.clearBufferAndCounters();
        return Map.of("success", true, "message", "Buffer and counters cleared");
    }

    @PostMapping("/config")
    public Map<String, Object> updateConfig(@RequestBody ConfigRequest request) {
        return service.updateConfig(request.routingMode(), request.pinnedModel(), request.eventThreshold(), request.actor());
    }

    @PostMapping("/hotswap")
    public Map<String, Object> hotSwap(@RequestBody HotSwapRequest request) throws Exception {
        return service.hotSwapModel(request.modelType(), request.path(), request.actor());
    }

    @PostMapping("/assess/{modelType}")
    public Map<String, Object> assess(@PathVariable String modelType,
                                      @RequestParam(required = false) String actor) {
        return service.runModelAssessment(modelType, actor);
    }

    @GetMapping("/changes")
    public List<ModelChangeEventEntity> changes(@RequestParam(required = false) String category) {
        return service.listChanges(category);
    }

    @PostMapping("/alerts/{id}/ack")
    public ModelChangeEventEntity ack(@PathVariable Long id) {
        return service.acknowledgeAlert(id);
    }

    @PostMapping("/alerts/ack-all")
    public Map<String, Object> ackAll() {
        int count = service.acknowledgeAll();
        return Map.of("success", true, "acknowledged", count);
    }

    /**
     * Polling endpoint used by the unified dashboard (bypassed by RequestTrackingFilter).
     */
    @GetMapping("/monitor/state")
    public Map<String, Object> monitorState() {
        return service.monitorSnapshot();
    }

    @GetMapping(value = "/monitor/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter monitorStream() {
        SseEmitter emitter = new SseEmitter(0L);
        monitorEmitters.add(emitter);
        emitter.onCompletion(() -> monitorEmitters.remove(emitter));
        emitter.onTimeout(() -> {
            monitorEmitters.remove(emitter);
            emitter.complete();
        });
        emitter.onError(e -> monitorEmitters.remove(emitter));

        try {
            emitter.send(SseEmitter.event().name("state").data(service.monitorSnapshot()));
        } catch (Exception ex) {
            monitorEmitters.remove(emitter);
            emitter.completeWithError(ex);
        }
        return emitter;
    }

    public record DetectRequest(
            Integer sampleIndex,
            Boolean sequential,
            Double bidPrice1,
            Double askPrice1,
            Double bidVol1,
            Double askVol1,
            String scenario
    ) {}

    public record CompareRequest(Integer sampleIndex, Boolean ingestNew) {}

    public record ConfigRequest(String routingMode, String pinnedModel, Double eventThreshold, String actor) {}

    public record HotSwapRequest(String modelType, String path, String actor) {}
}
