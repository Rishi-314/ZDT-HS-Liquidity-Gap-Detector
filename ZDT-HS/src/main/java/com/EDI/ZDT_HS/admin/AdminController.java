package com.EDI.ZDT_HS.admin;

import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.EDI.ZDT_HS.service.ModelHistoryService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin/models")
public class AdminController {

    private final NaiveVersionManager versionManager;
    private final ModelHistoryService historyService;

    public AdminController(NaiveVersionManager versionManager, ModelHistoryService historyService) {
        this.versionManager = versionManager;
        this.historyService = historyService;
    }

    @PostMapping("/load")
    public String load(@RequestParam String versionId, @RequestParam String path) throws Exception {
        versionManager.loadVersion(versionId, path);
        return "Loaded version: " + versionId;
    }

    @PostMapping("/swap")
    public String swap(@RequestParam String versionId) {
        versionManager.swapTo(versionId);
        return "Swapped to version: " + versionId;
    }

    @GetMapping("/current")
    public String current() {
        return versionManager.getCurrentVersionId();
    }

    @GetMapping("/history")
    public List<Map<String, Object>> history() {
        return historyService.recentVersions().stream()
                .map(v -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("versionId", v.getVersionId());
                    m.put("instanceId", v.getInstanceId());
                    m.put("modelPath", v.getModelPath());
                    m.put("loadedAt", v.getLoadedAt().toString());
                    m.put("closedAt", v.getClosedAt() == null ? null : v.getClosedAt().toString());
                    m.put("finalState", v.getFinalState());
                    return m;
                })
                .toList();
    }

    @GetMapping("/swaps")
    public List<Map<String, Object>> swaps() {
        return historyService.recentSwaps().stream()
                .map(s -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("from", s.getFromVersion());
                    m.put("to", s.getToVersion());
                    m.put("at", s.getSwappedAt().toString());
                    m.put("correlationId", s.getCorrelationId());
                    return m;
                })
                .toList();
    }
}