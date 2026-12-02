# ZDT-HS: Zero-Downtime Hot Swapping & Governed Lifecycle Management for ONNX Runtime

ZDT-HS is a Spring Boot and ONNX Runtime service engineered to study and solve the native concurrency hazards, memory retention defects, and operational governance gaps of hot-swapping machine learning models in production without restarting the JVM.

The system combines:
1. **A Lease-Pinned Cooperative Retirement Protocol** built around ONNX Runtime's `OrtSession.RunOptions.setTerminate(true)` and an asynchronous eviction watchdog with a bounded `QUARANTINED` fallback.
2. **A Dual-Control Governance Gate & Cryptographic Audit Ledger** enforcing separation of duty and tamper-evident SHA-256 hash chaining across all model lifecycle and swap events.
3. **A Category-Aware Model Assessment & Risk Classification Engine** combining automated runtime evaluators (`COMPUTED`) with human/CI-attested metrics (`SUBMITTED`) to optionally gate hot swaps.
4. **Empirical Crash-Reproduction Harnesses** (`CloseDuringRunHarness`, `CloseRaceHarness`, and PowerShell load/swap suites) quantifying native `OrtSession.close()` vs. `run()` race conditions across model scales (`MNIST-12` at 26 KB and `ResNet-50` at ~102 MB).

---

## Table of Contents

- [1. Research Problem & Architectural Overview](#1-research-problem--architectural-overview)
- [2. Core Subsystems & Architecture](#2-core-subsystems--architecture)
  - [2.1 Data & Inference Plane](#21-data--inference-plane)
  - [2.2 Lifecycle Management & Cooperative Cancellation](#22-lifecycle-management--cooperative-cancellation)
  - [2.3 Dual-Gate Swap Admission Control](#23-dual-gate-swap-admission-control)
  - [2.4 Category-Aware Assessment & Risk Engine](#24-category-aware-assessment--risk-engine)
  - [2.5 Tamper-Evident SHA-256 Audit Ledger](#25-tamper-evident-sha-256-audit-ledger)
  - [2.6 Observability, Telemetry & Web Consoles](#26-observability-telemetry--web-consoles)
- [3. Persistence Schema](#3-persistence-schema)
- [4. Empirical Evaluation & Findings Summary](#4-empirical-evaluation--findings-summary)
- [5. Repository Structure](#5-repository-structure)
- [6. API Reference](#6-api-reference)
- [7. Configuration, Build & Execution](#7-configuration-build--execution)

---

## 1. Research Problem & Architectural Overview

In-place model replacement patterns often assume that reference-counted wrappers around native inference engines can safely close a replaced model session once a timeout expires. Source inspection and empirical testing of `com.microsoft.onnxruntime:onnxruntime:1.19.2` demonstrate a critical native safety hazard:
- `OrtSession.closed` is a plain, non-volatile `boolean` with no lock, CAS, or active-run counter synchronizing `run()` and `close()`.
- `close()` frees the underlying C++ native session handle immediately while `run()` may still be executing in `onnxruntime.dll`.
- Across ~1,400 forked-JVM trials (`CloseDuringRunHarness`), forcing `OrtSession.close()` during an active `run()` causes a `99–100%` failure rate (`EXCEPTION_ACCESS_VIOLATION` crashes or hangs) inside the execution window.

ZDT-HS eliminates this native crash path via a **terminate-then-close** state machine and embeds the runtime inside a governed, auditable deployment pipeline:

```
                         +-----------------------------------+
                         |        HTTP Clients / UI          |
                         |  dashboard.html | assessment.html |
                         +-----------------+-----------------+
                                           |
                       CorrelationIdFilter & RequestTrackingFilter
                                           |
          +--------------------------------+--------------------------------+
          |                                |                                |
          v                                v                                v
+-------------------+           +--------------------+           +---------------------+
| Inference Plane   |           | Admin & Lifecycle  |           | Governance & Assess |
| /infer            |           | /admin/models/*    |           | /governance/*       |
+---------+---------+           +---------+----------+           +----------+----------+
          |                               |                                 |
          | acquireCurrent()              | swapTo(versionId)               | evaluate / approve
          v                               v                                 v
+-------------------+           +--------------------+           +---------------------+
| ModelVersion      |           | Dual Swap Gates    |           | AuditWriter (SHA256)|
| Lease Refcounting |<----------+ 1. GovernanceGate  |<----------+ & JPA Persistence   |
| & setTerminate()  |           | 2. AssessmentGate  |           | (H2 / PostgreSQL)   |
+---------+---------+           +--------------------+           +---------------------+
          |
          | Background Sweep (500 ms)
          v
+-------------------+
| Eviction Watchdog |---> Closes drained sessions (refcount == 0)
| (NaiveVersionMgr) |---> Quarantines hung sessions past drain-deadline-ms
+-------------------+
```

---

## 2. Core Subsystems & Architecture

### 2.1 Data & Inference Plane

Handled by `InferenceController` (`/infer`, `/infer/slow`) and `InferenceService`:
1. **Lease Acquisition:** Every inference call invokes `NaiveVersionManager.acquireCurrent()`, which reads the `AtomicReference<String> currentVersionId` and obtains a `ModelVersion.Lease`.
2. **Double-Checked Active Guard:** `ModelVersion.acquire()` checks `state == ACTIVE`, increments `activeRequests`, and re-checks `state == ACTIVE` (decrementing and throwing `IllegalStateException` on race) before returning a lease.
3. **Slow-Path Loop for Concurrency Testing:** `POST /infer/slow?sleepMs={ms}` executes real `OrtSession.run()` calls in a loop bound to the version's shared `OrtSession.RunOptions`, allowing `setTerminate(true)` to interrupt execution between iterations rather than masking native behavior with synthetic `Thread.sleep()`.
4. **Retry-Safe Retirement Handling:** If a session retires mid-request (`OrtException` or `IllegalStateException` while `state != ACTIVE`), `InferenceService` throws `ModelRetiredException`. Exception handlers return HTTP `503 Service Unavailable` with `Retry-After: 0` and `"retry_safe": true`, directing clients to retry immediately on the newly active model.
5. **Guaranteed Lease Release:** `lease.release()` runs in a `finally` block using an idempotent `AtomicBoolean`, ensuring exact reference counting even on cancellation.

### 2.2 Lifecycle Management & Cooperative Cancellation

Managed by `NaiveVersionManager` and `ModelVersion`:

```
  [ACTIVE]  <--- Accepts new leases via acquire()
     |
     | markForEviction() (triggered by swapTo() or @PreDestroy shutdown)
     v
  [DRAINING]  <--- Rejects new acquires; active runs continue
     |
     | runOptions.setTerminate(true)
     v
  [TERMINATING]  <--- Signals ONNX Runtime to abort active runs
     |
     +-----------------------------+
     | activeRequests == 0         | watchdog detects elapsed >= drain-deadline-ms
     v                             v
  [CLOSING]                 [QUARANTINED]
     |                       (session.close() intentionally skipped;
     | session.close()        native session leaked to prevent segfault)
     | remove Micrometer gauges
     | runOptions.close()
     v
  [CLOSED] ---> Removes entry from ConcurrentHashMap; records close asynchronously
```

Key architectural mechanisms:
- **Micrometer Gauge Hygiene:** Per-version gauges (`model.version.active.requests`, `model.version.retiring`) tagged with `version` and `instance` (UUID) are explicitly deregistered on `CLOSING` to prevent meter registry leaks across repeated swaps.
- **Asynchronous History Writer:** Load and close database writes are offloaded to a dedicated `history-writer` daemon executor so persistence latency never blocks hot-swap cutovers.
- **Crash Recovery:** On `@PostConstruct`, `ModelHistoryService.markAbandonedOnStartup()` flags any unclosed records from a prior crashed JVM run as `ABANDONED_ON_RESTART`.

### 2.3 Dual-Gate Swap Admission Control

`NaiveVersionManager.swapTo(versionId)` enforces two sequential admission gates before updating `currentVersionId`:

1. **`GovernanceGate.assertCanSwap(versionId)`:**
   - Looks up the version in `governed_versions`. (Unregistered versions pass through to preserve backward compatibility with legacy `/admin/models/load` workflows.)
   - Requires `GovernanceStatus.APPROVED`. Any other status appends a `SWAP_DENIED` audit event and throws `SwapDeniedException` (`409 Conflict`).
   - Governance workflow (`GovernanceService` & `GovernanceTransitions`):
     ```
     REGISTERED ---> VALIDATED ---> APPROVED ---> RETIRED
         |               |
         v               v
     VALIDATION_FAILED  REJECTED
         |
         +---> (re-validate resets to REGISTERED)
     ```
   - **Separation of Duty (Dual Control):** `GovernanceService.approve()` rejects self-approval (`registeredBy.equalsIgnoreCase(actor)`) with `409 Conflict`.
   - **Startup Bootstrapping:** `ZdtHsApplication` loads models defined under `zdt.models.*` and invokes `GovernanceService.bootstrapLoadedVersions()`, auto-registering and approving them under actor `system:bootstrap` if absent.

2. **`AssessmentGate.assertCanSwap(versionId)`:**
   - Disabled by default (`zdt.assessment.gate.enabled=false`) for zero-cost baseline benchmarking.
   - When enabled, fetches the latest `AssessmentEntity` for `versionId` and denies the swap (`SwapDeniedException` + `ASSESSMENT_GATE_DENIED` audit event) if:
     - No assessment exists;
     - `overallStatus == FAIL`;
     - `overallStatus == WARNING` and `zdt.assessment.gate.warning-blocks=true`; or
     - Any metric with `MetricSeverity.CRITICAL` in the active category profile has `NOT_ASSESSED` provenance or status.
   - Otherwise records `ASSESSMENT_GATE_APPROVED` with score and completeness metadata.

### 2.4 Category-Aware Assessment & Risk Engine

Implemented in `com.EDI.ZDT_HS.assessment`:

1. **Seeded Framework Profiles (`FrameworkProfileSeeder`):** On startup, seeds active profiles for five `ModelCategory` types (`TRADITIONAL_ML`, `DEEP_LEARNING`, `LLM`, `GENERATIVE_AI`, `OTHER`) across `CheckpointType` stages (`TRAINING`, `VALIDATION`, `FAIRNESS_EXPLAINABILITY`, `SECURITY_ROBUSTNESS`, etc.), along with 14 default `RecommendationRuleEntity` entries.
2. **Threshold Snapshotting (`AssessmentService.start`):** Captures the active profile's metric definitions into `thresholds_snapshot` (JSON CLOB) at assessment start for reproducibility.
3. **Evidence Provenance & Precedence (`AssessmentEngine.evaluate`):**
   - `EvidenceProvenance`: `COMPUTED`, `SUBMITTED`, `ATTESTED`, `NOT_ASSESSED`.
   - Four automated `MetricEvaluator` beans inspect runtime/artifact state during `evaluate()`:
     - `FileIntegrityEvaluator` (`file_integrity`): Recomputes SHA-256 of the model file on disk and compares it against the registered `GovernedVersionEntity.sha256` (`1.0` match, `0.0` mismatch).
     - `ModelLoadsEvaluator` (`model_loads`): Checks `NaiveVersionManager` for an active or draining `OrtSession` (`1.0` vs `0.0`).
     - `ShapeCheckEvaluator` (`input_shape_match`): Compares live `OrtSession.getInputInfo()` tensor shapes against the registered `inputShape`.
     - `LatencyP99Evaluator` (`latency_p99_ms`): Acquires a `ModelVersion.Lease`, executes 1 warmup + 20 timed dummy-tensor `OrtSession.run()` calls, and reports the 99th-percentile latency in milliseconds.
   - **Submitter Precedence:** If evidence for a `COMPUTED` metric was already submitted via `POST /governance/assessments/{id}/evidence` (`provenance == SUBMITTED`), the automated evaluator does not overwrite it.
4. **Scoring & Classification:**
   - **`MetricStatusResolver`:** Resolves numeric values against `warnBound`/`failBound` using `HIGHER_BETTER` or `LOWER_BETTER` directionality (or binary `>= 0.5` when bounds are null).
   - **`CheckpointEvaluator`:** Returns `FAIL` if any `CRITICAL` metric is `FAIL`; `WARNING` if any metric warns, a `STANDARD` metric fails, or a `required` metric is `NOT_ASSESSED`; otherwise `PASS`.
   - **`ComplianceScorer`:** Computes weighted `complianceScore` ($\text{PASS}=1.0$, $\text{WARNING}=0.5$, $\text{FAIL}=0.0$ over assessed weights) and `completenessPct` (assessed weight / required weight, capped at 100%).
   - **`RiskClassifier`:** Assigns `RiskClass`:
     - `CRITICAL`: Any `CRITICAL` metric is `FAIL`.
     - `HIGH`: Any `CRITICAL` metric is `NOT_ASSESSED`.
     - `MEDIUM`: `complianceScore < 70.0` or `completenessPct < 70.0`.
     - `LOW`: Otherwise.

### 2.5 Tamper-Evident SHA-256 Audit Ledger

Implemented by `AuditWriter` and `AuditVerifier`:
- Every governance, assessment, and gate decision is persisted sequentially to `audit_events` under a synchronized pessimistic database lock (`lockLatest()`).
- Each entry computes a deterministic SHA-256 digest over canonical pipe-delimited fields with sorted JSON payload keys (`ORDER_MAP_ENTRIES_BY_KEYS`):

$$\text{hash}_n = \text{SHA-256}(\text{prevHash}_{n-1} \parallel \text{seq}_n \parallel \text{timestamp}_n \parallel \text{eventType}_n \parallel \text{versionId}_n \parallel \text{actor}_n \parallel \text{correlationId}_n \parallel \text{payload}_n)$$

- Sequence `1` anchors to a 64-zero genesis hash (`"0".repeat(64)`).
- `GET /governance/audit/verify` replays the entire chain from `seq = 1`, flagging sequence gaps, `prevHash` mismatches, or payload/field tampering (`hash mismatch`).

### 2.6 Observability, Telemetry & Web Consoles

- **Filters:** `CorrelationIdFilter` propagates/generates `X-Request-Id` into SLF4J MDC (`correlationId`) and response headers; `RequestTrackingFilter` maintains a 60-second rolling deque (capped at 20,000 entries) computing 1s/10s throughput, $p_{50}/p_{95}/p_{99}$ latencies (microseconds), and in-flight counts.
- **Health & Metrics:** `ModelHealthIndicator` exposes loaded version states, active counts, and quarantined counts under `/actuator/health`. Micrometer exposes `model.load.count`, `model.swap.count`, `model.evict.count`, `model.quarantined.count`, and Prometheus metrics at `/actuator/prometheus`.
- **Web Consoles:**
  - `dashboard.html` (`/dashboard.html`): Live operations dashboard displaying model lifecycle states, JVM heap/non-heap, OS working set (via PowerShell `Get-Process`), JVM Native Memory Tracking (`jcmd <pid> VM.native_memory summary`), Chart.js latency/memory plots, and traffic/swap controls.
  - `assessment.html` (`/assessment.html`): Model Governance & Assessment console for registering/approving models, triggering evaluations, submitting metric evidence, inspecting risk classifications/recommendations, and verifying the audit chain.

---

## 3. Persistence Schema

Backed by Spring Data JPA / Hibernate 7 (H2 file DB `./data/zdt-hs` by default; PostgreSQL via `postgres` profile):

| Entity | Table | Purpose |
|---|---|---|
| `ModelVersionEntity` | `model_versions` | Tracks runtime load/close timestamps, `instance_id`, `model_path`, and `final_state` (`CLOSED`, `QUARANTINED`, `ABANDONED_ON_RESTART`). |
| `SwapEventEntity` | `swap_events` | Records runtime `from_version`, `to_version`, `swapped_at`, and `correlation_id`. |
| `GovernedVersionEntity` | `governed_versions` | Stores governance state (`GovernanceStatus`), SHA-256 artifact hash, tensor shapes, registrant, approver, and validation report. |
| `AuditEventEntity` | `audit_events` | Append-only hash-chained audit ledger (`seq`, `prev_hash`, `hash`, `event_type`, `actor`, `correlation_id`, `payload`). |
| `FrameworkProfileEntity` | `gov_framework_profile` | Category-specific governance profiles (`ModelCategory`, version, active flag). |
| `CheckpointDefinitionEntity` | `gov_checkpoint_def` | Ordered checkpoints (`CheckpointType`) within a profile. |
| `MetricDefinitionEntity` | `gov_metric_def` | Metric thresholds (`warn_bound`, `fail_bound`), `weight`, `severity`, and `evidence_mode`. |
| `AssessmentEntity` | `gov_assessment` | Assessment runs with `thresholds_snapshot`, `compliance_score`, `completeness_pct`, `risk_class`, and `overall_status`. |
| `CheckpointResultEntity` | `gov_checkpoint_result` | Per-checkpoint evaluated status and weighted score. |
| `MetricResultEntity` | `gov_metric_result` | Per-metric numeric/string values, `MetricStatus`, `EvidenceProvenance`, and `evidence_ref`. |
| `RecommendationRuleEntity` | `gov_recommendation_rule` | Remediation guidance mapped by `(metric_id, status)`. |

---

## 4. Empirical Evaluation & Findings Summary

Detailed logs, CSVs, and analyses are stored in `findings/` and `ZDT-HS/harness/results/`:

- **T1 Native Crash Characterization (`findings/finding-T1-close-during-run-crash.md`, `findings/final-results-table.md`):**
  - Across ~1,400 forked-JVM trials (`CloseDuringRunHarness` with `resnet50.onnx`), direct `OrtSession.close()` during `run()` failed in **99.0%–100%** of trials for delays between `0 ms` and `20.4 ms` (Wilson 95% CI `[96.3, 100]` for `0.5–20.4 ms`), dropping to `0.0%` once `close()` occurred after completion (`75+ ms`).
- **T1b/T1c Terminate-Then-Close Fix Validation (`findings/finding-T1b-terminate-fix-validated.md`, `findings/finding-T1c-application-level-validation.md`):**
  - Enabling `RunOptions.setTerminate(true)` before session close achieved **0% failures** across 200 harness trials (`0/100` at 30 ms hazard delay, `0/100` at 500 ms post-inference delay).
  - Application-level swap validation showed `3.5 ms` swap latency, clean abort of a 10,000 ms scheduled slow request in `957 ms` with HTTP `503`, and `0` `hs_err` native crash files.
- **Scale & Memory Containment (`findings/finding-10-session-memory-scales-with-model-size.md`, `findings/finding-11-timeout-policy-effectiveness-scales.md`):**
  - On `MNIST-12` (26 KB), bounded eviction reduced working-set growth under aggressive swaps from `+112 MB` to `+5.85 MB` (19× reduction) at a `0.175%` error rate (`5 / 2,857` mixed-load requests).
  - On `ResNet-50` (~100 MB), session footprint scales ~10,000–20,000× (`~50–100 MB` per session); forced eviction reclaimed `~1.9 GB` of native memory across 22 forced evictions during a 2-minute aggressive swap run.

---

## 5. Repository Structure

```
ZDT-HS/
├── README.md                                 # Complete architecture & research documentation
├── findings/                                 # Empirical notes, crash analyses, and paper draft abstracts
└── ZDT-HS/                                   # Spring Boot / Maven project root
    ├── pom.xml                               # Java 21, Spring Boot 4.0.8, ONNX Runtime 1.19.2, NMT config
    ├── mvnw / mvnw.cmd                       # Maven Wrapper
    ├── harness/                              # PowerShell experiment scripts & raw result logs
    │   ├── demo.ps1                          # End-to-end interactive demonstration
    │   ├── load-generator.ps1                # Concurrent workload generator
    │   ├── pinning-proof.ps1                 # In-flight lease pinning verification
    │   ├── run-experiment.ps1                # Automated benchmark runner
    │   ├── snapshot.ps1                      # Working-set & NMT memory snapshot utility
    │   ├── swap-loop.ps1                     # Continuous swap stress test
    │   └── test-state-machine.ps1            # Lifecycle & governance state transition tests
    └── src/
        ├── main/java/com/EDI/ZDT_HS/
        │   ├── ZdtHsApplication.java         # Entry point & startup model bootstrapper
        │   ├── admin/                        # AdminController (/admin/models/*)
        │   ├── assessment/                   # Framework profiles, evaluators, scorer, risk classifier, gate
        │   ├── config/                       # ZdtConfig (@ConfigurationProperties prefix="zdt")
        │   ├── dashboard/                    # DashboardController (/api/dashboard/*)
        │   ├── domain/                       # Core JPA entities (ModelVersion, SwapEvent, GovernedVersion, AuditEvent)
        │   ├── error/                        # GlobalExceptionHandler
        │   ├── governance/                   # GovernanceController, Service, Gate, AuditWriter, AuditVerifier
        │   ├── inference/                    # InferenceController, Service, ModelRetiredException(Handler)
        │   ├── lifecycle/                    # ModelVersion, NaiveVersionManager, CloseDuringRun*/CloseRace* harnesses
        │   ├── observability/                # CorrelationIdFilter, RequestTrackingFilter, ModelHealthIndicator
        │   ├── repository/                   # Core Spring Data JPA repositories
        │   └── service/                      # ModelHistoryService
        ├── main/resources/
        │   ├── application.yml               # Default H2 + server + zdt configuration
        │   ├── application-postgres.yml      # PostgreSQL profile
        │   ├── models/                       # model-v1.onnx, model-v2.onnx, model-v3.onnx, model-rest-v4.onnx, resnet50.onnx
        │   └── static/                       # dashboard.html, assessment.html
        └── test/java/com/EDI/ZDT_HS/         # 16 unit and Spring Boot integration test classes
```

---

## 6. API Reference

### Inference (`/infer`)
| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/infer` | Run inference (`{"data": float[], "shape": long[]}`) on the current model. |
| `POST` | `/infer/slow?sleepMs=5000` | Run repeated `OrtSession.run()` loops for `sleepMs` ms before returning output. |

### Model Administration (`/admin/models`)
| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/admin/models/load?versionId={id}&path={path}` | Load an ONNX model into memory as standby (`ACTIVE`, not current). |
| `POST` | `/admin/models/swap?versionId={id}` | Validate `GovernanceGate` and `AssessmentGate`, promote `{id}`, and evict prior version. |
| `GET` | `/admin/models/current` | Return current active `versionId`. |
| `GET` | `/admin/models/history` | Return model load/close history from `model_versions`. |
| `GET` | `/admin/models/swaps` | Return the 50 most recent swap records from `swap_events`. |

### Governance & Audit (`/governance`)
| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/governance/versions` | Register candidate (`versionId`, `path`, `actor`, optional `reason`), load standby, hash SHA-256. |
| `POST` | `/governance/versions/{id}/validate` | Validate candidate runtime presence and record metadata report. |
| `POST` | `/governance/versions/{id}/approve` | Approve validated candidate (`actor` must differ from registrant). |
| `POST` | `/governance/versions/{id}/reject` | Reject candidate (`actor`, `reason`). |
| `GET` | `/governance/versions` | List all governed versions ordered by registration time descending. |
| `GET` | `/governance/versions/{id}` | Retrieve single governed version record. |
| `GET` | `/governance/audit` | Return full sequential audit ledger (`audit_events`). |
| `GET` | `/governance/audit/verify` | Verify SHA-256 hash chain (`{"ok": bool, "lastSeq": long, "message": string}`). |

### Assessment & Frameworks (`/governance/assessments`, `/governance/frameworks`)
| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/governance/frameworks` | List all active category profiles, checkpoints, and metric definitions. |
| `GET` | `/governance/assessments` | List all assessments ordered by start time descending. |
| `POST` | `/governance/assessments` | Start assessment (`{"versionId", "category", "useCaseOverlay", "actor"}`). |
| `POST` | `/governance/assessments/{id}/evidence` | Submit metric evidence (`{"metricId", "value", "valueString", "actor", "evidenceRef"}`). |
| `POST` | `/governance/assessments/{id}/evaluate` | Run `COMPUTED` evaluators, score checkpoints/compliance, classify risk, and audit. |
| `GET` | `/governance/assessments/{id}/report` | Fetch full hierarchical assessment report with recommendations and disclaimers. |
| `GET` | `/governance/assessments/version/{versionId}` | List assessment summaries for a given `versionId`. |

### Telemetry & Operations
| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/dashboard.html` | Live Operations Dashboard UI. |
| `GET` | `/assessment.html` | Model Governance & Assessment Console UI. |
| `GET` | `/api/dashboard/state` | Current version, loaded version states, memory (JVM/WS/NMT), lifecycle counters. |
| `GET` | `/api/dashboard/live` | Rolling 60s RPS, $p_{50}/p_{95}/p_{99}$ latencies, in-flight count, last 30 requests. |
| `GET` | `/actuator/health` | Health status including custom `model` indicator (and `/liveness`, `/readiness`). |
| `GET` | `/actuator/prometheus` | Prometheus metrics scrape endpoint. |

---

## 7. Configuration, Build & Execution

### Prerequisites
- **JDK 21+** (`java.version` in `pom.xml` is `21`)
- **Maven 3.9+** or included `./mvnw` / `mvnw.cmd`
- **Windows (`jcmd` & PowerShell)** for NMT/working-set telemetry in `DashboardController` and `harness/*.ps1`

### Key Configuration (`ZDT-HS/src/main/resources/application.yml`)
- `server.port`: `8081` (`server.shutdown: graceful`)
- `zdt.model.drain-deadline-ms`: `5000`
- `zdt.model.watchdog-interval-ms`: `500`
- `zdt.model.max-input-floats`: `1000000`
- `zdt.model.max-request-bytes`: `20971520` (20 MiB)
- `zdt.inference.request-timeout-ms`: `30000`
- `zdt.assessment.gate.enabled`: `false` (set `true` to enforce assessment gate on `/admin/models/swap`)
- `zdt.assessment.gate.warning-blocks`: `false`
- `zdt.models`: Preloads `v1` (`src/main/resources/models/model-v1.onnx`) and `v2` (`src/main/resources/models/model-v2.onnx`)

### Build, Test & Run
```bash
cd ZDT-HS
./mvnw clean package
./mvnw spring-boot:run
```

Note: `spring-boot-maven-plugin` automatically passes `-XX:NativeMemoryTracking=summary` when running via `spring-boot:run`.

To run the test suite:
```bash
./mvnw test
```

To run with PostgreSQL (`application-postgres.yml`):
```bash
DB_URL=jdbc:postgresql://localhost:5432/zdths DB_USER=zdths DB_PASSWORD=zdths \
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres
```
