package com.EDI.ZDT_HS.benchmark;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/benchmark")
public class BenchmarkController {

    private final BenchmarkService benchmarkService;
    private final BenchmarkReportWriter reportWriter;

    public BenchmarkController(BenchmarkService benchmarkService, BenchmarkReportWriter reportWriter) {
        this.benchmarkService = benchmarkService;
        this.reportWriter = reportWriter;
    }

    @PostMapping("/run")
    public ResponseEntity<?> run(@RequestBody(required = false) BenchmarkModels.BenchmarkRequest request,
                                 @RequestParam(defaultValue = "false") boolean async) throws Exception {
        if (async) {
            String runId = benchmarkService.startAsync(request);
            return ResponseEntity.accepted().body(Map.of("accepted", true, "runId", runId));
        }
        return ResponseEntity.ok(benchmarkService.runBlocking(request));
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return benchmarkService.getStatus();
    }

    @GetMapping("/latest")
    public ResponseEntity<?> latest() {
        BenchmarkModels.BenchmarkReport rep = benchmarkService.getLatestReport();
        if (rep == null) {
            return ResponseEntity.ok(Map.of("available", false));
        }
        return ResponseEntity.ok(rep);
    }

    @GetMapping("/history")
    public List<Map<String, Object>> history() {
        return reportWriter.listSavedRuns();
    }

    @GetMapping("/runs/{runId}")
    public BenchmarkModels.BenchmarkReport getRun(@PathVariable String runId) {
        return reportWriter.loadRun(runId);
    }

    @GetMapping(value = "/runs/{runId}/csv", produces = "text/csv")
    public ResponseEntity<String> downloadCsv(@PathVariable String runId) {
        BenchmarkModels.BenchmarkReport rep = reportWriter.loadRun(runId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"zdt-hs-" + runId + "-comparison.csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(reportWriter.renderComparisonCsv(rep));
    }
}
