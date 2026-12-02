# ZDT-HS System Architecture

This document provides the complete technical architecture of **ZDT-HS (Zero-Downtime Hot Swapping)** for research reference, system analysis, and design verification.

---

## 1. Architectural Goals & Design Rationale

ZDT-HS investigates and resolves structural safety defects in zero-downtime machine learning model serving over native C++ inference runtimes (`com.microsoft.onnxruntime:onnxruntime:1.19.2` in Java 21 / Spring Boot 4.0.8). Specifically, the architecture addresses:

1. **Native Use-After-Free / Access Violation Hazards:** In ONNX Runtime 1.19.2, `OrtSession.closed` is a plain non-volatile `boolean` with no lock, CAS, or active-run counter synchronizing `OrtSession.run()` and `OrtSession.close()`. Closing a session concurrently with an active `run()` causes `EXCEPTION_ACCESS_VIOLATION` in `onnxruntime.dll` (observed in 99–100% of trials within the execution window in `CloseDuringRunHarness`).
2. **Unbounded Memory Pinning & Registry Leaks:** Naive reference counting allows slow or stalled requests to pin retired sessions indefinitely in native memory, while per-version Micrometer gauges leak registry entries across repeated swaps.
3. **Uncontrolled Runtime Mutation:** Production model swaps require dual-control approval, category-aware pre-deployment verification, and tamper-evident auditability without adding latency to the inference hot path.

---

## 2. High-Level Layered Architecture

```
+-----------------------------------------------------------------------------------+
|                                 Presentation Layer                                |
|   dashboard.html (Operations & NMT)     |     assessment.html (Governance UI)     |
+-----------------------------------------+-----------------------------------------+
                                          | HTTP / JSON
+-----------------------------------------v-----------------------------------------+
|                              Servlet Filter Pipeline                              |
|  1. CorrelationIdFilter (Order: HIGHEST_PRECEDENCE) -> X-Request-Id / MDC         |
|  2. RequestTrackingFilter (Order: LOWEST_PRECEDENCE - 10) -> 60s Sliding Window   |
+-----------------------------------------+-----------------------------------------+
                                          |
        +---------------------------------+---------------------------------+
        |                                 |                                 |
        v                                 v                                 v
+---------------+               +-------------------+               +---------------+
| Inference API |               |    Admin API      |               | Governance &  |
| /infer        |               | /admin/models/*   |               | Assessment    |
| /infer/slow   |               |                   |               | /governance/* |
+-------+-------+               +---------+---------+               +-------+-------+
        |                                 |                                 |
        | acquireCurrent()                | swapTo(id)                      | evaluate /
        |                                 |                                 | approve
        v                                 v                                 v
+---------------+               +-------------------+               +---------------+
| InferenceSvc  |               | Dual Swap Gates   |               | GovernanceSvc |
|               |               | 1. GovernanceGate |               | AssessmentEng |
|               |               | 2. AssessmentGate |               | AuditWriter   |
+-------+-------+               +---------+---------+               +-------+-------+
        |                                 |                                 |
        +----------------+----------------+                                 |
                         |                                                  |
                         v                                                  |
+---------------------------------------------------+                       |
|            Lifecycle & Native Runtime             |                       |
|  NaiveVersionManager  <--->  ModelVersion         |                       |
|  - AtomicReference<String> currentVersionId       |                       |
|  - ConcurrentHashMap<String, ModelVersion>        |                       |
|  - ScheduledExecutorService ("eviction-watchdog") |                       |
|  - ExecutorService ("history-writer")             |                       |
|  - OrtEnvironment / OrtSession / RunOptions       |                       |
+-------------------------+-------------------------+                       |
                          |                                                 |
                          v                                                 v
+-----------------------------------------------------------------------------------+
|                         Persistence Layer (Spring Data JPA)                       |
|  H2 File Database (./data/zdt-hs, default)  |  PostgreSQL (profile: postgres)     |
+-----------------------------------------------------------------------------------+
```

---

## 3. Request Filtering & Hot-Path Isolation

Every incoming HTTP request traverses two servlet filters before reaching Spring MVC controllers:

1. **`CorrelationIdFilter`** (`@Order(Ordered.HIGHEST_PRECEDENCE)`):
   - Reads `X-Request-Id` from the request header or generates an 8-character UUID prefix.
   - Binds the ID to SLF4J `MDC` under key `correlationId` and echoes it in the `X-Request-Id` response header.
   - Guarantees end-to-end traceability across inference logs, swap events (`SwapEventEntity.correlationId`), and audit ledger entries (`AuditEventEntity.correlationId`).
2. **`RequestTrackingFilter`** (`@Order(Ordered.LOWEST_PRECEDENCE - 10)`):
   - Bypasses `/actuator`, `/api/dashboard`, `/h2-console`, and static asset extensions (`.html`, `.js`, `.css`, `.ico`) to prevent monitoring self-interference.
   - Tracks `inFlight` count via `AtomicInteger` and records `RequestStat(timestamp, latencyMicros, path, method, status)` into a `ConcurrentLinkedDeque` pruned to a 60-second window (safety cap: 20,000 entries).
   - Computes 1-second request count, 10-second RPS, $p_{50}/p_{95}/p_{99}$ latencies, and a 30-item reverse-chronological ticker (`Snapshot`).

---

## 4. Inference Plane & Lease-Pinning Protocol

Implemented in `InferenceController` and `InferenceService`:

```
Client POST /infer
   │
   ▼
NaiveVersionManager.acquireCurrent()
   │  Reads AtomicReference<String> currentVersionId
   │  Looks up ModelVersion in ConcurrentHashMap
   ▼
ModelVersion.acquire()
   │  1. Check state == ACTIVE
   │  2. activeRequests.incrementAndGet()
   │  3. Re-check state == ACTIVE (if changed, decrement and throw IllegalStateException)
   │  4. Return Lease(version)
   ▼
Execute OrtSession.run()
   │  - Fast path (/infer): single session.run(inputs)
   │  - Slow path (/infer/slow?sleepMs=N): loop session.run(inputs, outputNames, lease.getRunOptions())
   │    until deadline, then final run
   │
   ├── Success ──► finally: lease.release() (idempotent AtomicBoolean CAS) ──► float[] 200 OK
   │
   └── OrtException / IllegalStateException while state != ACTIVE
          │
          ▼
       Throw ModelRetiredException(retiredVersion, currentVersion)
          │
          ▼
       finally: lease.release() ──► HTTP 503 Service Unavailable
                                    Header: Retry-After: 0
                                    Body: { error: "model_version_retired", retry_safe: true, ... }
```

### Design Properties
- **Zero-Lock Fast Path:** `acquireCurrent()` avoids coarse mutual exclusion; synchronization relies on `AtomicReference`, `ConcurrentHashMap`, and an atomic double-checked refcount in `ModelVersion.acquire()`.
- **Cooperative Native Cancellation:** On `/infer/slow`, `session.run()` binds the `ModelVersion`'s shared `OrtSession.RunOptions`. When `setTerminate(true)` fires during retirement, ONNX Runtime aborts execution cleanly with `OrtException`, which `InferenceService` translates into a retry-safe `503`.
- **Idempotent Lease Release:** `ModelVersion.Lease.release()` uses `AtomicBoolean.compareAndSet(false, true)` inside a `finally` block, preventing double-decrements.

---

## 5. Model Lifecycle State Machine & Eviction Watchdog

`ModelVersion` enforces a six-state deterministic lifecycle coordinated with `NaiveVersionManager`:

```
                    loadVersion()
                         │
                         ▼
                 ┌───────────────┐
                 │    ACTIVE     │  accepts acquire(); isActive() == true
                 └───────┬───────┘
                         │ markForEviction() [CAS ACTIVE -> DRAINING]
                         ▼
                 ┌───────────────┐
                 │   DRAINING    │  rejects new acquire(); existing runs proceed
                 └───────┬───────┘
                         │ [CAS DRAINING -> TERMINATING]
                         │ terminatedAtMs = now; runOptions.setTerminate(true)
                         ▼
                 ┌───────────────┐
                 │  TERMINATING  │
                 └───────┬───────┘
                         │
        ┌────────────────┴────────────────┐
        │ activeRequests == 0             │ watchdog: elapsed >= drainDeadlineMs
        │ (via doRelease() or sweep())    │ && activeRequests > 0
        ▼                                 ▼
┌───────────────┐                 ┌───────────────┐
│    CLOSING    │                 │  QUARANTINED  │
└───────┬───────┘                 └───────────────┘
        │ session.close()           Deliberately leaks OrtSession
        │ model.evict.count++       model.quarantined.count++
        │ remove Micrometer gauges  Eliminates native segfault risk
        │ runOptions.close()
        ▼
┌───────────────┐
│    CLOSED     │  onClosed callback removes map entry & records close in DB
└───────────────┘
```

### Watchdog & Shutdown Guarantees
- **Background Watchdog (`eviction-watchdog`):** A daemon `ScheduledExecutorService` runs `sweep()` every `zdt.model.watchdog-interval-ms` (default `500` ms), invoking `checkDrainDeadline(drainDeadlineMs)` (default `5000` ms) on all loaded versions.
- **Bounded Memory vs. Crash Safety:** If an inference thread remains blocked in native code past `drainDeadlineMs`, the watchdog transitions the version to `QUARANTINED` via CAS (`TERMINATING -> QUARANTINED`) rather than invoking `session.close()` concurrently with a live native execution frame.
- **Gauge Leak Prevention:** Each `ModelVersion` registers two Micrometer gauges tagged by `(version, instance)` (`model.version.active.requests` and `model.version.retiring`). Both are explicitly removed from `MeterRegistry` during `transitionToClosed()`.
- **Asynchronous History Persistence (`history-writer`):** `loadVersion()` and `onClosed` callbacks submit database writes (`ModelHistoryService.recordLoad` / `recordClose`) to a single-thread daemon executor so JPA I/O never delays inference or swap cutovers.
- **Graceful Shutdown & Crash Recovery:** `@PreDestroy stopWatchdog()` marks all loaded versions for eviction and polls up to `drainDeadlineMs` for clean closure. On subsequent startup (`@PostConstruct`), `ModelHistoryService.markAbandonedOnStartup()` updates any unclosed rows in `model_versions` to `finalState = "ABANDONED_ON_RESTART"`.

---

## 6. Dual-Gate Swap Admission Control

`NaiveVersionManager.swapTo(versionId)` requires the target version to be loaded and `ACTIVE`, and then evaluates two sequential admission gates before atomically updating `currentVersionId`:

```
POST /admin/models/swap?versionId=X
   │
   ├─► Check target loaded & ACTIVE ──(no)──► 400 / 409
   │
   ├─► Gate 1: GovernanceGate.assertCanSwap(X)
   │      ├─ Not in governed_versions? ──► Pass (legacy backward compatibility)
   │      ├─ Status != APPROVED? ────────► Audit SWAP_DENIED + 409 Conflict
   │      └─ Status == APPROVED? ────────► Audit SWAP_REQUESTED
   │
   ├─► Gate 2: AssessmentGate.assertCanSwap(X)
   │      ├─ zdt.assessment.gate.enabled == false? ──► Pass (zero cost)
   │      ├─ No AssessmentEntity for X? ─────────────► Audit ASSESSMENT_GATE_DENIED + 409
   │      ├─ overallStatus == FAIL? ─────────────────► Audit ASSESSMENT_GATE_DENIED + 409
   │      ├─ overallStatus == WARNING & warningBlocks?► Audit ASSESSMENT_GATE_DENIED + 409
   │      ├─ Any CRITICAL metric NOT_ASSESSED? ──────► Audit ASSESSMENT_GATE_DENIED + 409
   │      └─ Otherwise ──────────────────────────────► Audit ASSESSMENT_GATE_APPROVED
   │
   └─► currentVersionId.getAndSet(X)
          ├─ model.swap.count++
          ├─ ModelHistoryService.recordSwap(prev, X)
          └─ previous.markForEviction()
```

### Governance State Machine (`GovernanceService` & `GovernanceTransitions`)

```
                       validate() fails
  ┌──────────────┐ ───────────────────────► ┌───────────────────┐
  │  REGISTERED  │ ◄─────────────────────── │ VALIDATION_FAILED │
  └──────┬───────┘   re-validate() resets   └─────────┬─────────┘
         │                                            │ reject()
         │ validate() passes                          ▼
         ▼                                  ┌───────────────────┐
  ┌──────────────┐       reject()           │     REJECTED      │
  │  VALIDATED   │ ───────────────────────► └───────────────────┘
  └──────┬───────┘
         │ approve() [actor != registeredBy]
         ▼
  ┌──────────────┐       (terminal)       ┌───────────────────┐
  │   APPROVED   │ ─────────────────────► │      RETIRED      │
  └──────────────┘                        └───────────────────┘
```

- **Separation of Duty:** `GovernanceService.approve()` enforces `registeredBy != actor` (case-insensitive trim comparison); self-approval throws `IllegalStateException` (`409 Conflict`).
- **Startup Auto-Bootstrapping:** `ZdtHsApplication.init()` loads models configured under `zdt.models.*` (`v1`, `v2`), invokes `governanceService.bootstrapLoadedVersions()` (auto-approving them under `system:bootstrap` if not already in `governed_versions`), and swaps to the first configured model.

---

## 7. Category-Aware Assessment & Risk Engine

The `com.EDI.ZDT_HS.assessment` subsystem provides structured, framework-driven model evaluation.

### 7.1 Seeded Profiles & Checkpoints (`FrameworkProfileSeeder`)
At startup (`@Order(1) ApplicationRunner`), profiles are seeded for five `ModelCategory` types (`TRADITIONAL_ML`, `DEEP_LEARNING`, `LLM`, `GENERATIVE_AI`, `OTHER`), organizing metrics across `CheckpointType` phases (`DATA_PREPARATION`, `TRAINING`, `VALIDATION`, `FAIRNESS_EXPLAINABILITY`, `SECURITY_ROBUSTNESS`, `DEPLOYMENT_APPROVAL`, `MONITORING`, `RETIREMENT`) alongside 14 default `RecommendationRuleEntity` remediation rules.

| Category | Checkpoints Seeded | Key Metrics (`COMPUTED` / `SUBMITTED`) |
|---|---|---|
| `TRADITIONAL_ML` | `VALIDATION`, `FAIRNESS_EXPLAINABILITY` | `file_integrity`, `model_loads`, `latency_p99_ms`, `input_shape_match` (`COMPUTED`); `accuracy`, `f1_score`, `fairness_gap` (`SUBMITTED`) |
| `DEEP_LEARNING` | `TRAINING`, `VALIDATION`, `SECURITY_ROBUSTNESS` | `file_integrity`, `model_loads`, `latency_p99_ms`, `throughput_rps`, `memory_footprint_mb`, `input_shape_match`, `perturbation_robustness` (`COMPUTED`); `overfitting_gap`, `accuracy` (`SUBMITTED`) |
| `LLM` | `VALIDATION`, `SECURITY_ROBUSTNESS` | `file_integrity`, `model_loads`, `latency_p99_ms`, `context_window_tokens`, `input_shape_match` (`COMPUTED`); `hallucination_rate`, `faithfulness_score`, `toxicity_rate`, `prompt_injection_success` (`SUBMITTED`) |
| `GENERATIVE_AI` | `VALIDATION`, `SECURITY_ROBUSTNESS` | `file_integrity`, `model_loads`, `latency_p99_ms`, `input_shape_match` (`COMPUTED`); `fid_score`, `safety_flag_rate` (`SUBMITTED`) |
| `OTHER` | `VALIDATION` | `file_integrity`, `model_loads`, `input_shape_match` (`COMPUTED`); `custom_metric` (`SUBMITTED`) |

*(Note: Automated `MetricEvaluator` beans currently exist for `file_integrity`, `model_loads`, `input_shape_match`, and `latency_p99_ms`; other `COMPUTED`-mode metrics without a registered `MetricEvaluator` bean remain `NOT_ASSESSED` unless submitted via `/evidence`.)*

### 7.2 Automated Evaluators & Precedence (`AssessmentEngine`)
During `POST /governance/assessments/{id}/evaluate`:
1. **Submitter Precedence:** If a `MetricResultEntity` already has `provenance == EvidenceProvenance.SUBMITTED`, automated `MetricEvaluator` execution is skipped for that metric so human/CI evidence is preserved.
2. **Registered `MetricEvaluator` Beans:**
   - `FileIntegrityEvaluator` (`file_integrity`): Streams the file at `GovernedVersionEntity.sourcePath`, computes SHA-256, and compares it against `GovernedVersionEntity.sha256` (`1.0` match, `0.0` mismatch).
   - `ModelLoadsEvaluator` (`model_loads`): Verifies `NaiveVersionManager` holds a loaded `OrtSession` in `ACTIVE` or `DRAINING` state (`1.0` / `0.0`).
   - `ShapeCheckEvaluator` (`input_shape_match`): Compares live `OrtSession.getInputInfo()` tensor shapes against `GovernedVersionEntity.inputShape`.
   - `LatencyP99Evaluator` (`latency_p99_ms`): Acquires a `ModelVersion.Lease`, generates a zero-filled `OnnxTensor` matching the model's input shape (replacing dynamic `<= 0` dimensions with `1`), runs 1 warmup + 20 timed `session.run()` calls, and records the 20th sorted sample (p99 in ms).

### 7.3 Status Resolution, Scoring & Risk Classification

1. **`MetricStatusResolver`:**
   - Null value $\rightarrow$ `NOT_ASSESSED`.
   - Binary metric (`warnBound == null && failBound == null`) $\rightarrow$ `PASS` if `value >= 0.5`, else `FAIL`.
   - `HIGHER_BETTER`: `>= warnBound` $\rightarrow$ `PASS`; `>= failBound` $\rightarrow$ `WARNING`; `< failBound` $\rightarrow$ `FAIL`.
   - `LOWER_BETTER`: `<= warnBound` $\rightarrow$ `PASS`; `<= failBound` $\rightarrow$ `WARNING`; `> failBound` $\rightarrow$ `FAIL`.
2. **`CheckpointEvaluator`:**
   - `FAIL` if any `CRITICAL` metric in the checkpoint has status `FAIL`.
   - `WARNING` if any metric is `WARNING`, any `STANDARD` metric is `FAIL`, or any `required` metric is `NOT_ASSESSED`.
   - `PASS` otherwise.
3. **`ComplianceScorer`:**
   - Assigns factors: `PASS = 1.0`, `WARNING = 0.5`, `FAIL = 0.0`.
   - `complianceScore` $= \text{round}_{0.1}\left(\frac{\sum_{m \in \text{assessed}} \text{factor}_m \cdot w_m}{\sum_{m \in \text{assessed}} w_m} \times 100\right)$
   - `completenessPct` $= \min\left(100.0,\; \text{round}_{0.1}\left(\frac{\sum_{m \in \text{assessed}} w_m}{\sum_{m \in \text{required}} w_m} \times 100\right)\right)$
4. **`RiskClassifier`:**
   - `CRITICAL`: Any `CRITICAL` metric has status `FAIL`.
   - `HIGH`: Any `CRITICAL` metric is `NOT_ASSESSED`.
   - `MEDIUM`: `complianceScore < 70.0` or `completenessPct < 70.0`.
   - `LOW`: Otherwise.
5. **Audit & Threshold Immutability:** `AssessmentService.start()` snapshots all active metric definitions into `AssessmentEntity.thresholdsSnapshot` (JSON CLOB), and `AssessmentService.getReport()` appends explicit disclaimers noting self-asserted actor identity and rule-based internal risk classification.

---

## 8. Cryptographic Audit Ledger

Implemented by `AuditWriter` and `AuditVerifier` over the `audit_events` table:

- **Concurrency Control:** `AuditWriter.append()` is `synchronized` and acquires a pessimistic database lock via `AuditEventRepository.lockLatest()` before reading the latest sequence number `seq` and `hash`.
- **Canonical Serialization:** Event payload maps are sorted recursively by key (`SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS` + `TreeMap`), and timestamps are truncated to microseconds (`ChronoUnit.MICROS`).
- **Hash Chaining:**

$$\text{hash}_n = \text{SHA-256}\big(\text{prevHash}_{n-1} \parallel \text{"|"} \parallel \text{seq}_n \parallel \text{"|"} \parallel \text{timestamp}_n \parallel \text{"|"} \parallel \text{eventType}_n \parallel \text{"|"} \parallel \text{versionId}_n \parallel \text{"|"} \parallel \text{actor}_n \parallel \text{"|"} \parallel \text{correlationId}_n \parallel \text{"|"} \parallel \text{payload}_n\big)$$

- **Genesis Anchor:** Entry `seq = 1` sets `prevHash = "0".repeat(64)` (`AuditWriter.GENESIS`).
- **Verification (`GET /governance/audit/verify`):** `AuditVerifier.verify()` iterates through `findAllByOrderBySeqAsc()`, validating contiguous `seq` numbering, `prevHash` linkage, and recomputed SHA-256 hashes.

---

## 9. Persistence Data Model

| Domain | Entity | Table | Primary Key & Key Columns |
|---|---|---|---|
| **Lifecycle** | `ModelVersionEntity` | `model_versions` | `id` (auto), `version_id`, `instance_id`, `model_path`, `loaded_at`, `closed_at`, `final_state` |
| **Lifecycle** | `SwapEventEntity` | `swap_events` | `id` (auto), `from_version`, `to_version`, `swapped_at`, `correlation_id` |
| **Governance** | `GovernedVersionEntity` | `governed_versions` | `version_id`, `governance_status`, `sha256`, `source_path`, `input_shape`, `output_shape`, `registered_by`, `approved_by`, `rejected_by`, `validation_report` |
| **Audit** | `AuditEventEntity` | `audit_events` | `seq` (unique), `event_timestamp`, `event_type`, `version_id`, `actor`, `correlation_id`, `payload`, `prev_hash`, `hash` |
| **Assessment** | `FrameworkProfileEntity` | `gov_framework_profile` | `id`, `category`, `use_case_overlay`, `version`, `active` |
| **Assessment** | `CheckpointDefinitionEntity` | `gov_checkpoint_def` | `id`, `profile_id` (FK), `checkpoint_type`, `ordinal`, `required` |
| **Assessment** | `MetricDefinitionEntity` | `gov_metric_def` | `id`, `checkpoint_def_id` (FK), `metric_id`, `direction`, `warn_bound`, `fail_bound`, `weight`, `severity`, `evidence_mode` |
| **Assessment** | `AssessmentEntity` | `gov_assessment` | `id` (UUID), `version_id`, `category`, `framework_version`, `thresholds_snapshot`, `compliance_score`, `completeness_pct`, `risk_class`, `overall_status` |
| **Assessment** | `CheckpointResultEntity` | `gov_checkpoint_result` | `id`, `assessment_id` (FK), `checkpoint_type`, `status`, `weighted_score` |
| **Assessment** | `MetricResultEntity` | `gov_metric_result` | `id`, `assessment_id` (FK), `metric_id`, `value_double`, `value_string`, `status`, `provenance`, `evidence_ref` |
| **Assessment** | `RecommendationRuleEntity` | `gov_recommendation_rule` | `id`, `metric_id`, `status`, `recommendation_text` |

---

## 10. Observability & Telemetry Architecture

- **`ModelHealthIndicator` (`@Component("model")`):** Contributes to `/actuator/health` (`UP` when `currentVersionId` is loaded, `DOWN` otherwise) with `current_state`, `current_active_requests`, `loaded_versions`, per-version `states`, and `quarantined_versions` (when $> 0$).
- **Micrometer Metrics:**
  - Counters: `model.load.count`, `model.swap.count`, `model.evict.count`, `model.quarantined.count`
  - Dynamic Gauges (per active instance): `model.version.active.requests`, `model.version.retiring`
  - Exposed via `/actuator/metrics` and `/actuator/prometheus`.
- **`DashboardController` (`/api/dashboard/state`, `/api/dashboard/live`):**
  - Reports JVM heap/non-heap memory via `ManagementFactory.getMemoryMXBean()`.
  - Samples Windows process working set (`powershell.exe Get-Process -Id <pid>`) and JVM Native Memory Tracking (`jcmd <pid> VM.native_memory summary`, requiring `-XX:NativeMemoryTracking=summary` configured in `pom.xml`), each cached for 2 seconds.

---

## 11. Experimental Validation Harnesses

To isolate and quantify native runtime behavior independently of HTTP framing, the repository includes two standalone forked-JVM harnesses in `com.EDI.ZDT_HS.lifecycle` alongside PowerShell load/swap drivers in `ZDT-HS/harness/`:

- **`CloseDuringRunHarness` / `CloseDuringRunChild`:** Forks an isolated child JVM per trial on `resnet50.onnx`, sweeping `close()` delays (`0` to `5000` ms) across active `OrtSession.run()` execution and classifying exit codes and newly generated `hs_err_pid*.log` crash dumps into `clean`, `late`, `other`, `hung`, and `crashed`.
- **`CloseRaceHarness` / `CloseRaceChild`:** Tests concurrent `run()` vs. `close()` entry races and `RunOptions.setTerminate(true)` termination behavior across repeated trials.
- **PowerShell Experiment Suite (`ZDT-HS/harness/`):** Includes `run-experiment.ps1`, `load-generator.ps1`, `swap-loop.ps1`, `pinning-proof.ps1`, `snapshot.ps1`, `test-state-machine.ps1`, and `demo.ps1` for reproducing Workload A (fast inference), Workload B (mixed 10% slow inference), and Workload C (aggressive hot-swapping) across `MNIST-12` and `ResNet-50`.
