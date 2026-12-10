# Member 3 Guide: Hardware Monitoring, Reliability & Benchmarking

**Primary Owner Scope:** `hardware/` (`HardwareMonitoringService`, `HardwareSafetyGate`, `SelfHealingService`), `observability/` (`CorrelationIdFilter`, `RequestTrackingFilter`, `ModelHealthIndicator`), `benchmark/` (`BenchmarkService`, `ConventionalHotSwapEngine`, `BenchmarkMetricsCollector`, `BenchmarkModels`, `BenchmarkReportWriter`), and `harness/*.ps1`.

---

## 1. Problem Your Module Solves

1. **Thermal & Memory Swap Hazards:** Loading a second ONNX session during a hot swap temporarily doubles model RAM (`processBaseline + 2 * modelFootprint`) and spikes CPU load. Swapping under high temperature or low RAM can cause OOM kills or thermal throttling.
2. **Autonomous Degradation Without Operator Intervention:** When CPU temperature exceeds `78.0 °C` or RAM headroom is exhausted, the system must automatically fall back to quantized INT8 models and restore FP32 once cooled—without rapid oscillation.
3. **Empirical Proof vs. Conventional Hot Swaps:** You must prove quantitatively that ZDT-HS eliminates stop-the-world downtime and native crashes compared to a conventional `ReentrantReadWriteLock` + `OrtSession.close()` engine.

---

## 2. Required Fundamentals

- **Telemetry & Time-Series:** Polling intervals (500 ms), rolling ring buffers (`HISTORY_CAPACITY = 120`), linear thermal slope ($dT/dt$) prediction, and hysteresis control loops.
- **JVM & OS Diagnostics:** `OperatingSystemMXBean`, `MemoryMXBean`, LibreHardwareMonitor HTTP JSON (`:8085/data.json`), and SLF4J MDC (`correlationId`).
- **Benchmarking & Percentiles:** `System.nanoTime()` latency histograms ($p_{50}/p_{95}/p_{99}$), throughput (RPS), error rates, and stop-the-world vs. concurrent lock-free execution.
- **Spring Boot Actuator:** `HealthIndicator` (`/actuator/health`) and `OncePerRequestFilter`.

---

## 3. Architecture & Working

1. **Hardware Telemetry & Predictive Safety (`HardwareMonitoringService` & `HardwareSafetyGate`):**
   - Polls CPU temperature, clock ratio, RAM, and page faults every `500 ms`.
   - Computes predicted post-swap peak temperature: $T_{\text{peak}} = T_{\text{cur}} + \max(dT/dt, 0) \times \text{drainWindowSec}$.
   - Dynamically scales `effectiveDrainDeadlineMs` between `2000 ms` and `20000 ms` based on CPU clock ratio.
   - `HardwareSafetyGate` (Gate 3) blocks normal FP32 swaps if $T_{\text{cur}}$ or $T_{\text{peak}} \ge 80.0^\circ\text{C}$ or dual-session RAM headroom is insufficient.
2. **Hysteresis Self-Healing (`SelfHealingService`):**
   - Subscribes to `HardwareMonitoringService` telemetry snapshots.
   - **Trigger (`>= 78.0 °C` or `peak >= 80.0 °C` or `!ramSufficient`):** Swaps inference to `v1-int8` via `NaiveVersionManager.swapToSelfHealing()` and routes liquidity detection to `liquidity-tcn-int8`.
   - **Hysteresis Hold (`68.0 °C – 78.0 °C`):** Holds INT8 to prevent thrashing.
   - **Restore (`< 68.0 °C` and RAM sufficient):** Restores the prior FP32 model after `healingCooldownMs` (`3000 ms`).
3. **Observability (`CorrelationIdFilter`, `RequestTrackingFilter`, `ModelHealthIndicator`):**
   - `RequestTrackingFilter` maintains a 60s `ConcurrentLinkedDeque` (capped at 20,000 entries) computing 1s/10s RPS and $p_{50}/p_{95}/p_{99}$ latencies while bypassing `/actuator`, `/api/dashboard`, `/api/hardware`, and static assets.
4. **Benchmarking (`BenchmarkService` vs. `ConventionalHotSwapEngine`):**
   - Runs paired Phase 1 (stop-the-world `ConventionalHotSwapEngine` with `ReentrantReadWriteLock`) and Phase 2 (ZDT-HS `NaiveVersionManager`) workloads across the 4 liquidity models using isolated `LiquidityFeatureEngine` instances.
   - `BenchmarkReportWriter` outputs `benchmark-report.json`, `benchmark-report.md`, `benchmark-comparison.csv`, and `benchmark-raw-repetitions.csv` under `benchmark-results/<runId>/`.

---

## 4. Actual Code Walkthrough

- **`HardwareMonitoringService.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/HardwareMonitoringService.java`):
  - `evaluateSwapAdmission(String versionId, boolean isSelfHealing)`: Computes thermal slope, predicted peak, dual-session RAM requirement, and returns `SwapAdmissionEvaluation`.
  - `getEffectiveDrainDeadlineMs()` & `getCurrentClockRatio()`: Adjusts watchdog drain deadline under CPU throttling.
- **`HardwareSafetyGate.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/HardwareSafetyGate.java`):
  - `assertCanSwap(versionId, isSelfHealing)`: Appends `HARDWARE_GATE_APPROVED` or `HARDWARE_GATE_DENIED` to `AuditWriter` and throws `SwapDeniedException` on failure.
- **`SelfHealingService.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/SelfHealingService.java`):
  - `evaluatePolicy(cpuTempC, predictedPeakC, ramSufficient)`: Synchronized on `transitionLock`, enforces `healingCooldownMs`, calls `triggerInt8Fallback()` or `restoreFp32Model()`, and records `HealingEvent` + audit events.
- **`RequestTrackingFilter.java` & `ModelHealthIndicator.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/observability/`):
  - `RequestTrackingFilter.snapshot()`: Computes `reqLastSecond`, `reqPerSecondTenSec`, `p50Micros`, `p95Micros`, `p99Micros`, `inFlight`.
  - `ModelHealthIndicator.health()`: Reports `UP`/`DOWN` with loaded version states and `quarantined_versions`.
- **`ConventionalHotSwapEngine.java` & `BenchmarkMetricsCollector.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/`):
  - `ConventionalHotSwapEngine.swapBlocking()`: Acquires `rwLock.writeLock()`, closes old session, loads new session, causing `inferWithTimeout()` callers to throw `SwapBlockedTimeoutException`.
  - `BenchmarkMetricsCollector`: Samples process memory, CPU utilization, CPU temperature, and page faults every `50 ms`.

---

## 5. Step-by-Step Execution Flow

1. `HardwareMonitoringService` polls sensors every `500 ms`, updates `HistoryPoint` ring buffer, and notifies `SelfHealingService`.
2. If temperature crosses `78.0 °C`, `SelfHealingService` calls `versionManager.swapToSelfHealing("v1-int8", "SELF_HEALING_INT8")` and `liquidityService.setThermalFallback(true, "liquidity-tcn-int8", reason)`.
3. When a user triggers `POST /api/benchmark/run`, `BenchmarkService` executes Phase 1 (`ConventionalHotSwapEngine`) and Phase 2 (ZDT-HS), collects metrics via `BenchmarkMetricsCollector`, and persists reports via `BenchmarkReportWriter`.

---

## 6. Integration with Other Members

- **With Member 1 (`NaiveVersionManager`, `AuditWriter`):** `HardwareSafetyGate` is Gate 3 inside `NaiveVersionManager.executeSwap()`. `NaiveVersionManager.sweep()` queries your `getEffectiveDrainDeadlineMs()`. `SelfHealingService` and `HardwareSafetyGate` log to `AuditWriter`.
- **With Member 2 (`LiquidityMonitorService`, `LiquidityFeatureEngine`, `InferenceService`):** `SelfHealingService` toggles `liquidityService.setThermalFallback()`. `BenchmarkService` drives `LiquidityFeatureEngine.createIsolatedInstance()` and `InferenceService.inferVersion()`.
- **With Member 4 (`HardwareMonitoringController`, `BenchmarkController`, `DashboardController`):** Controllers expose your telemetry, self-healing logs, and benchmark reports.

---

## 7. Practical Demonstration

1. Check live telemetry & self-healing status: `GET http://localhost:8081/api/hardware/metrics` and `GET /api/hardware/self-healing`.
2. Check Actuator health: `GET http://localhost:8081/actuator/health`.
3. Run a quick benchmark: `POST http://localhost:8081/api/benchmark/run?async=false` and inspect `benchmark-results/<runId>/benchmark-report.md` comparing Phase 1 (`ConventionalHotSwapEngine`) vs. Phase 2 (ZDT-HS) downtime and error rates.

---

## 8. Viva Questions & Answers

1. **Q: Why does `SelfHealingService` use a `68 °C – 78 °C` hysteresis band instead of a single threshold?**
   A: A single threshold (e.g., `78 °C`) would cause rapid fallback/restore thrashing ("flapping") when temperature hovers around `78 °C`. Hysteresis holds INT8 until temperature cools safely below `68 °C`.
2. **Q: How does `HardwareSafetyGate` estimate dual-session RAM requirements?**
   A: During a hot swap, both the outgoing and incoming `OrtSession` exist in memory simultaneously, so it checks available RAM against `processBaseline + 2 * modelFootprint`.
3. **Q: Why does `RequestTrackingFilter` exclude `/api/dashboard`, `/api/hardware`, and static files?**
   A: So dashboard polling and SSE heartbeats do not pollute production inference RPS and $p_{99}$ latency metrics.
4. **Q: What does `ConventionalHotSwapEngine` demonstrate in the benchmark?**
   A: It models the "Before ZDT-HS" baseline using a `ReentrantReadWriteLock`, showing how stop-the-world `OrtSession.close()` + reload blocks inference threads and causes SLA timeouts.

---

## 9. Individual Coding Tasks & Testing Instructions

### Coding Tasks (Implement on `feat/m3-hardware-benchmark`)
1. **Cross-Platform Linux Thermal & RSS Fallback (`HardwareMonitoringService.java`):**
   - Add Linux `/sys/class/thermal/thermal_zone*/temp` (millidegrees C) and `/proc/self/status` (`VmRSS`) fallback probes when LibreHardwareMonitor is offline on non-Windows hosts.
2. **Self-Healing Oscillation Flap Guard (`SelfHealingService.java`):**
   - Track fallback/restore transitions in a 5-minute sliding window; if transitions exceed 3 cycles, lock INT8 fallback for an extended cooldown and emit a `SELF_HEALING_FLAP_LOCK` audit event.

### Testing Instructions
```bash
cd ZDT-HS
./mvnw test -Dtest="HardwareMonitoringServiceTest,HardwareMonitoringIntegrationTest,PipelineLifecycleIntegrationTests,BenchmarkIntegrationTests"
```
Add unit tests for `SelfHealingService` flap-guard locking and `BenchmarkReportWriter` comparison assertions.
