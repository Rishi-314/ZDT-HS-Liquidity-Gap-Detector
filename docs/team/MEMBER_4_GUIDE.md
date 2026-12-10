# Member 4 Guide: Backend APIs, Frontend, Dashboard & Integration

**Primary Owner Scope:** `ZdtHsApplication.java`, `config/ZdtConfig.java`, `error/GlobalExceptionHandler.java`, `admin/AdminController.java`, `inference/InferenceController.java`, `governance/GovernanceController.java`, `assessment/controller/AssessmentController.java`, `assessment/controller/FrameworkController.java`, `hardware/HardwareMonitoringController.java`, `liquidity/LiquidityController.java`, `benchmark/BenchmarkController.java`, `dashboard/DashboardController.java`, `resources/static/*`, and `resources/application*.yml`.

---

## 1. Problem Your Module Solves

1. **Unified Control & Observability Surface:** Operators and automated clients need clean REST endpoints, Server-Sent Events (SSE) streams, and interactive web consoles to trigger inference, execute governed hot swaps, inspect three-gate readiness, monitor hardware thermals, and run benchmarks.
2. **Consistent Error Contracts:** Native retirement (`ModelRetiredException`), gate denials (`SwapDeniedException`), and missing versions (`VersionNotFoundException`) must map to deterministic HTTP status codes (`503`, `409`, `404`, `400`) with machine-readable JSON envelopes.

---

## 2. Required Fundamentals

- **Spring MVC & REST:** `@RestController`, `@RequestMapping`, `@RequestBody`, `@RequestParam`, `@PathVariable`, `ResponseEntity`, and `@RestControllerAdvice`.
- **Server-Sent Events (SSE):** `SseEmitter`, `MediaType.TEXT_EVENT_STREAM_VALUE`, lifecycle callbacks (`onCompletion`, `onTimeout`, `onError`), and background broadcast executors.
- **JVM Process Diagnostics:** `ProcessHandle.current().pid()`, `ManagementFactory.getMemoryMXBean()`, and off-thread `jcmd` Native Memory Tracking (NMT) / OS working-set polling.
- **Frontend Web Stack:** Vanilla HTML5, CSS (`zdt-design.css`), JavaScript (`zdt-ui.js`), `EventSource` (SSE), `fetch()`, and Chart.js visualizations.

---

## 3. Architecture & Working

Your module is the **API Gateway & Presentation Layer**:
1. **Bootstrap & Config (`ZdtHsApplication`, `ZdtConfig`, `application.yml`):**
   - `ZdtHsApplication.init()` loads all models configured under `zdt.models.*`, calls `governanceService.bootstrapLoadedVersions()`, and activates the initial model.
   - `ZdtConfig` binds `@ConfigurationProperties(prefix = "zdt")` for drain deadlines, input limits, CORS, and hardware self-healing thresholds.
2. **REST & SSE Controllers (9 Controllers):**
   - `InferenceController` (`/infer`, `/infer/slow`)
   - `AdminController` (`/admin/models/load|swap|retire|gates|current|history|swaps`)
   - `GovernanceController` (`/governance/versions*`, `/governance/audit*`)
   - `AssessmentController` & `FrameworkController` (`/governance/assessments*`, `/governance/frameworks`)
   - `HardwareMonitoringController` (`/api/hardware/metrics|history|self-healing|gates|stream`)
   - `LiquidityController` (`/api/liquidity/detect|compare|status|history|clear|config|hotswap|assess|changes|alerts|monitor/state|monitor/stream`)
   - `BenchmarkController` (`/api/benchmark/run|status|latest|history|runs/{id}|runs/{id}/csv`)
   - `DashboardController` (`/api/dashboard/state|live|stream`)
3. **Global Error Handling (`GlobalExceptionHandler`):**
   - Maps `ModelRetiredException` -> `503 Service Unavailable` + `Retry-After: 0` + `"retry_safe": true`.
   - Maps `SwapDeniedException` -> `409 Conflict`, `VersionNotFoundException` -> `404 Not Found`, `IllegalArgumentException` -> `400 Bad Request`.
4. **Web Consoles (`resources/static/`):**
   - `index.html` (Unified Portal), `dashboard.html` (Live Ops & Memory), `models.html` (Three-Gate & Hot Swap), `hardware.html` (Thermals & Self-Healing), `benchmark.html` (Phase 1 vs. Phase 2), `assessment.html` (Risk & Compliance), `audit.html` (SHA-256 Ledger).

---

## 4. Actual Code Walkthrough

- **`DashboardController.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/dashboard/DashboardController.java`):
  - `startBackgroundTelemetry()`: Starts two daemon executors—`dashboard-process-probe` (polls OS working set every 2s and `jcmd` NMT every 5s off the HTTP thread) and `dashboard-telemetry-sampler` (pushes `TelemetrySample` to a 60-entry `ringBuffer` and broadcasts SSE `SseEmitter` events every 1s).
- **`GlobalExceptionHandler.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/error/GlobalExceptionHandler.java`):
  - `envelope(code, status, message)`: Builds standardized error payloads with `error`, `status`, `message`, `timestamp`, and `correlationId`.
- **`LiquidityController.java` & `HardwareMonitoringController.java`**:
  - Manage `CopyOnWriteArrayList<SseEmitter>` lists with `0L` timeout and scheduled heartbeats, removing dead emitters on `onCompletion`/`onTimeout`/`onError`.
- **`AdminController.java` & `BenchmarkController.java`**:
  - Thin HTTP adapters delegating to `NaiveVersionManager`, `ModelHistoryService`, `BenchmarkService`, and `BenchmarkReportWriter` (including `text/csv` download with `Content-Disposition`).

---

## 5. Step-by-Step Execution Flow

1. Browser opens `http://localhost:8081/dashboard.html`.
2. `zdt-ui.js` connects to `/api/dashboard/stream` via `EventSource` and polls `/api/dashboard/state` for loaded model states, JVM heap, OS working set, NMT committed MB, and self-healing status.
3. Operator clicks "Swap Model" in `models.html` -> `POST /admin/models/swap?versionId=v2`.
4. If Gate 1/2/3 denies the swap, `SwapDeniedException` bubbles to `GlobalExceptionHandler`, returning HTTP `409` JSON which `models.html` displays with the exact gate reason.

---

## 6. Integration with Other Members

- **With Member 1:** `AdminController`, `GovernanceController`, `AssessmentController`, and `FrameworkController` expose M1's lifecycle, governance, assessment, and audit services. `DashboardController` reads `NaiveVersionManager.getLoadedVersions()`.
- **With Member 2:** `InferenceController` and `LiquidityController` expose M2's `InferenceService` and `LiquidityMonitorService` (including SSE state streaming).
- **With Member 3:** `HardwareMonitoringController` and `BenchmarkController` expose M3's telemetry, self-healing, and benchmark runners. `DashboardController` reads `RequestTrackingFilter.snapshot()` and `SelfHealingService`.

---

## 7. Practical Demonstration

1. Start the server (`cd ZDT-HS && ./mvnw spring-boot:run`).
2. Open `http://localhost:8081/` in a browser and navigate across all 7 consoles (`dashboard.html`, `models.html`, `hardware.html`, `benchmark.html`, `assessment.html`, `audit.html`).
3. Verify SSE live updates on `dashboard.html` and `hardware.html` while running `POST /api/liquidity/detect` in another terminal.
4. Trigger an invalid swap (e.g., an unapproved model) and show the structured `409 Conflict` JSON from `GlobalExceptionHandler`.

---

## 8. Viva Questions & Answers

1. **Q: Why does `DashboardController` poll OS working set and `jcmd` NMT on a background `processProbeExecutor` instead of inside `/api/dashboard/state`?**
   A: Spawning `jcmd` or querying OS process counters is slow (~50–200 ms). Caching it asynchronously keeps `/api/dashboard/state` sub-millisecond and prevents HTTP thread starvation.
2. **Q: Why does `GlobalExceptionHandler` return `Retry-After: 0` and `"retry_safe": true` on `ModelRetiredException`?**
   A: Because `NaiveVersionManager` has already atomically switched `currentVersionId` to the new model; retrying immediately (`0` seconds) routes the client cleanly to the active version.
3. **Q: How are dead SSE clients cleaned up in `DashboardController` and `HardwareMonitoringController`?**
   A: Each `SseEmitter` registers `onCompletion`, `onTimeout`, and `onError` callbacks to remove itself from the `CopyOnWriteArrayList`, and broadcast loops catch send exceptions and remove stale emitters.
4. **Q: How does `ZdtHsApplication.init()` avoid overwriting an already-set active version?**
   A: It checks `if (versionManager.getCurrentVersionId() == null)` before calling `activateInitial(first)`.

---

## 9. Individual Coding Tasks & Testing Instructions

### Coding Tasks (Implement on `feat/m4-api-dashboard-ui`)
1. **Request DTO Validation & `400` Error Envelope (`InferenceController.java`, `LiquidityController.java`, `GlobalExceptionHandler.java`):**
   - Add Jakarta Bean Validation annotations (`@NotNull`, `@NotEmpty`, `@DecimalMin`, `@DecimalMax`) on `InferRequest` and `ConfigRequest`, add `@Valid`, and handle `MethodArgumentNotValidException` in `GlobalExceptionHandler` with field-level error details.
2. **Resilient SSE Reconnect & Status Indicator (`static/js/zdt-ui.js`):**
   - Add an exponential-backoff `EventSource` wrapper (`connectSseWithRetry(url, handlers)`) and a live connection-status pill (`LIVE` / `RECONNECTING`) shared across `dashboard.html` and `hardware.html`.

### Testing Instructions
```bash
cd ZDT-HS
./mvnw test -Dtest="ZdtHsApplicationTests,GovernanceControllerTests"
```
Add `@WebMvcTest` / `MockMvc` tests for `AdminController`, `DashboardController`, `LiquidityController`, and `BenchmarkController` verifying HTTP status codes (`200`, `400`, `409`, `503`) and JSON envelopes.
