# ZDT-HS (Zero Downtime Hot Swapping)

ZDT-HS is a high-reliability Java service for executing ONNX machine learning
inference while loading, validating, and switching model versions in production
without downtime or JVM crashes.

It pairs an ONNX Runtime lifecycle manager — featuring lease-based reference
counting, cooperative cancellation via `RunOptions.setTerminate`, and watchdog
quarantine — with a dual-control **Model Governance Gate**, a category-aware
**Model Assessment Engine**, and a cryptographically verifiable SHA-256 audit
ledger. Operational state, memory metrics (heap, non-heap, working set, and JVM
Native Memory Tracking), latency distributions, and per-checkpoint compliance
reports are exposed via two live web dashboards and Spring Boot Actuator.

The current protocol emerged from a documented research finding (see
`findings/finding-T1-close-during-run-crash.md`): force-closing an
`OrtSession` while `session.run()` is executing on another thread crashes the
JVM natively **99–100% of the time** inside a ~28 ms window, confirmed across
1,400 trials. The `setTerminate`-based state machine documented below is the
validated fix — 0% failure rate across 200 harness trials and 965 ms mean
abort latency in application tests.

---

## Table of Contents

- [Core Architecture](#core-architecture)
  - [Model Lifecycle State Machine](#model-lifecycle-state-machine)
  - [Governance Gate (Dual-Control Approval)](#governance-gate-dual-control-approval)
  - [Assessment Engine (Category-Aware Compliance)](#assessment-engine-category-aware-compliance)
  - [Cryptographic Audit Ledger](#cryptographic-audit-ledger)
  - [Two-Gate Architecture](#two-gate-architecture)
- [Technology Stack](#technology-stack)
- [Repository Structure](#repository-structure)
- [Prerequisites](#prerequisites)
- [Build and Execution](#build-and-execution)
- [Governance API](#governance-api)
- [Assessment API](#assessment-api)
- [Model Administration API](#model-administration-api)
- [Inference API](#inference-api)
- [Operational Dashboards](#operational-dashboards)
- [Configuration and Persistence](#configuration-and-persistence)
- [Testing](#testing)
- [Experimentation Harnesses](#experimentation-harnesses)
- [Research Findings](#research-findings)

---

## Core Architecture

### Model Lifecycle State Machine

Each loaded model version progresses through a thread-safe lifecycle managed by
`NaiveVersionManager` and `ModelVersion`:

```
  +--------------+
  |    ACTIVE    | <--- Accepts new request leases (acquireCurrent())
  +--------------+
         |
         | markForEviction() triggered on hot swap or shutdown
         v
  +--------------+
  |   DRAINING   | <--- Rejects new acquires; existing runs continue
  +--------------+
         |
         | runOptions.setTerminate(true)
         v
  +--------------+
  | TERMINATING  | <--- In-flight runs receive termination signal
  +--------------+
     |        |
     |        +-----------------------------+
     | refcount == 0                        | drain deadline exceeded
     v                                      v
+----------+                         +---------------+
| CLOSING  |                         |  QUARANTINED  | (deliberate leak to
+----------+                         +---------------+  prevent segfault)
     |
     | session.close()
     v
+----------+
|  CLOSED  |
+----------+
```

1. **Lease Reference Counting:** Incoming requests acquire an auto-closeable
   `ModelVersion.Lease`. If the model is not in `ACTIVE` state, the acquire
   fails immediately.
2. **Cooperative Cancellation:** During a swap, the outgoing version transitions
   to `DRAINING` and then `TERMINATING`. The service fires
   `RunOptions.setTerminate(true)` on native ONNX execution. In-flight runs
   abort cleanly and return an HTTP `503 Service Unavailable` with
   `retry_safe: true`.
3. **Quarantine Protection:** A background watchdog sweeps active models every
   500 ms. If a terminating model fails to drain within the configured drain
   deadline (default `5000` ms) due to hung inferences, it transitions to
   `QUARANTINED`. Its native session is intentionally leaked rather than closed
   while threads are executing native code, eliminating native segmentation
   faults and JVM crashes.

### Governance Gate (Dual-Control Approval)

Models can be placed under formal governance before being eligible for hot
swapping:

```
[Candidate ONNX File]
         |
         | POST /governance/versions
         v
   REGISTERED --------> VALIDATION_FAILED
         |                      |
         | POST .../validate    | retry
         v                      v
     VALIDATED <----------------+
      |      |
      |      | POST .../reject
      |      v
      |   REJECTED
      |
      | POST .../approve (requires different actor than registrant)
      v
   APPROVED --------> RETIRED
      |
      +---> Eligible for /admin/models/swap
```

- **Separation of Duty (Dual Control):** Self-approval is rejected
  (`409 Conflict`). The actor approving a version must differ from the
  registrant.
- **Swap Gating (`GovernanceGate`):** Swapping to an unapproved governed model
  fails with HTTP `409 Conflict` (`swap_denied`). Unregistered legacy models
  remain swappable for backward compatibility.
- **Startup Auto-Bootstrap:** At startup, configured models (e.g. `v1`, `v2`)
  are loaded and auto-bootstrapped as `APPROVED` with actor
  `system:bootstrap`.

### Assessment Engine (Category-Aware Compliance)

On top of the approval gate sits a **second, orthogonal gate** — the Assessment
Engine. Where Governance answers *"has a human approved this model?"*,
Assessment answers *"does this model meet the required lifecycle checks for
its category?"* A model can be `APPROVED` but not yet assessed, or assessed
`FAIL` and thus blocked from swap.

**Five model categories** with distinct metric profiles:

| Category | Metrics | Checkpoints |
|---|---|---|
| `TRADITIONAL_ML` | 7 | Validation, Fairness & Explainability |
| `DEEP_LEARNING` | 8 | Training, Validation, Security & Robustness |
| `LLM` | 8 | Validation, Security & Robustness |
| `GENERATIVE_AI` | 5 | Validation, Security & Robustness |
| `OTHER` | 3 | Validation |

**Metric provenance is mandatory and visible:**

- **`COMPUTED`** — the platform ran the check (file integrity SHA-256, model
  loads, latency p99, input shape match, throughput, memory, perturbation
  robustness).
- **`SUBMITTED`** — an external pipeline posted the value via
  `POST /governance/assessments/{id}/evidence` (accuracy, F1, fairness gaps,
  hallucination, toxicity, prompt injection resistance, FID, etc.).
- **`ATTESTED`** — a human signed off.
- **`NOT_ASSESSED`** — no evidence. **Reduces completeness. Never treated as
  PASS.**

**Scoring is two-dimensional:**

- **Compliance Score** = weighted average over *assessed* metrics only
  (PASS=1.0, WARNING=0.5, FAIL=0.0). Range: 0–100%.
- **Completeness** = share of required metric weight that has evidence.
  Range: 0–100%.

**The two numbers are always shown together.** A 95% score at 40% completeness
is not the same as 95% at 100% — the UI never displays one without the other.

**Risk classification** (internal rating, not regulatory):

- `CRITICAL` — any CRITICAL metric failed
- `HIGH` — any CRITICAL metric is `NOT_ASSESSED`
- `MEDIUM` — score < 70 or completeness < 70
- `LOW` — otherwise

**Scoring snapshots** the framework version and thresholds at assessment start,
so old reports remain reproducible after threshold edits.

### Cryptographic Audit Ledger

All governance actions, assessment events, and runtime swap events are written
to an append-only audit trail (`audit_events` table) using a tamper-evident
SHA-256 hash chain:

```
hash_n = SHA-256(prevHash || seq || timestamp || eventType
                 || versionId || actor || correlationId || payload)
```

- Sequence begins at `seq = 1` with `prevHash` set to 64 zeros
  (`0000...0000`).
- Integrity can be verified at any time via `GET /governance/audit/verify`,
  which detects sequence gaps, invalid hashes, or modified payloads and
  pinpoints the exact tampered row.

**Tamper-evidence, not tamper-proofing:** a privileged database administrator
could theoretically rewrite the entire chain. In production, anchor the head
hash to an external immutable store (git commit, signed log, external ledger).
The mechanism is here; the anchor is the operator's choice.

### Two-Gate Architecture

A swap passes through **two sequential checks**, each independently configurable:

```
                        POST /admin/models/swap?versionId=v3
                                     |
                                     v
                    +-------------------------------+
                    |  GovernanceGate (always on)   |
                    |  status == APPROVED ?         |
                    +-------------------------------+
                        |                    |
                     no |                    | yes
                        v                    v
                   409 Conflict     +-------------------------------+
                                    |  AssessmentGate (flag-gated)  |
                                    |  latest assessment PASS/     |
                                    |  WARNING-tolerant ?          |
                                    +-------------------------------+
                                        |                    |
                                     no |                    | yes
                                        v                    v
                                   409 Conflict         Swap proceeds
                                    (assessment)         (state machine
                                                          retirement fires)
```

The AssessmentGate is disabled by default
(`zdt.assessment.gate.enabled: false`) so the assessment layer can be added to
an existing deployment without changing swap behavior. When enabled, an
unassessed or failed model cannot be swapped in.

The T1 safety property — clean abort of in-flight inference with zero native
crashes — is preserved regardless of which gate is on. Verified: 965 ms mean
abort latency, HTTP 503 with `retry_safe: true`, zero `hs_err_pid*.log` files.

---

## Technology Stack

- **Runtime & Language:** Java 21+ (tested on JDK 26)
- **Framework:** Spring Boot 4.0.8 (Spring Web MVC, Spring Data JPA, Actuator)
- **Inference Engine:** Microsoft ONNX Runtime 1.19.2
- **Data Persistence:** Spring Data JPA / Hibernate, H2 Database (default,
  file-backed) and PostgreSQL
- **Serialization:** Jackson 3 (`tools.jackson.*`)
- **Metrics & Observability:** Micrometer, Prometheus Actuator endpoint,
  JVM Native Memory Tracking (NMT)
- **Frontend:** Vanilla HTML5, CSS3, ES6 JavaScript, Chart.js 4.4.1

---

## Repository Structure

```
ZDT-HS/
├── README.md
├── findings/                          # Research findings, T1 crash analysis, benchmarks
├── harness/                           # PowerShell benchmark + experiment scripts
└── ZDT-HS/                            # Maven application root
    ├── pom.xml
    ├── mvnw / mvnw.cmd
    ├── data/                          # H2 file storage (zdt-hs.mv.db)
    └── src/
        ├── main/
        │   ├── java/com/EDI/ZDT_HS/
        │   │   ├── ZdtHsApplication.java
        │   │   ├── admin/             # AdminController (load, swap, history, swaps)
        │   │   ├── config/            # ZdtConfig (@ConfigurationProperties)
        │   │   ├── dashboard/         # DashboardController (/api/dashboard/state, /live)
        │   │   ├── domain/            # JPA entities & enums
        │   │   ├── error/             # GlobalExceptionHandler
        │   │   ├── governance/        # GovernanceController, Service, Gate, Audit
        │   │   ├── inference/         # InferenceController, Service
        │   │   ├── lifecycle/         # ModelVersion, NaiveVersionManager
        │   │   ├── observability/     # CorrelationIdFilter, ModelHealthIndicator
        │   │   ├── assessment/        # Assessment engine (see below)
        │   │   │   ├── config/        # AssessmentGateProperties
        │   │   │   ├── controller/    # AssessmentController, FrameworkController
        │   │   │   ├── domain/        # ModelCategory, CheckpointType, entities
        │   │   │   ├── evaluator/     # MetricEvaluator SPI + implementations
        │   │   │   ├── repository/    # Spring Data JPA repos
        │   │   │   └── service/       # AssessmentEngine, Gate, Service, Scorer,
        │   │   │                      # RiskClassifier, MetricStatusResolver
        │   │   ├── repository/        # Governance + audit repositories
        │   │   └── service/           # ModelHistoryService
        │   └── resources/
        │       ├── application.yml
        │       ├── application-postgres.yml
        │       ├── static/dashboard.html      # Runtime operations dashboard
        │       ├── static/assessment.html     # Compliance assessment dashboard
        │       └── models/                    # Sample ONNX models
        │           ├── model-v1.onnx
        │           ├── model-v2.onnx
        │           ├── model-v3.onnx
        │           ├── model-rest-v4.onnx
        │           └── resnet50.onnx          # ~102 MB vision model
        └── test/
            ├── java/com/EDI/ZDT_HS/
            │   ├── ZdtHsApplicationTests.java
            │   ├── governance/             # 14 tests
            │   └── assessment/             # 48 tests (frameworks, engine, gates, evaluators)
            └── resources/
```

---

## Prerequisites

- **JDK:** 21 or later.
- **Maven:** 3.9+ (or use the included `mvnw` wrapper).
- **OS:** Platform independent. Windows recommended for full harness and NMT
  tooling (uses `jcmd` and PowerShell).

---

## Build and Execution

```bash
cd ZDT-HS
./mvnw clean package     # build
./mvnw spring-boot:run   # run (port 8081)
./mvnw test              # run all 63 tests
```

At startup:
1. Pre-configured models (`v1`, `v2`) are loaded from
   `src/main/resources/models/`.
2. Both are registered and auto-bootstrapped as `APPROVED` by
   `system:bootstrap`.
3. Framework profiles for all five categories are seeded.
4. `v1` is activated as the current model.

---

## Governance API

Base path: `/governance`

| Method | Endpoint | Description |
|---|---|---|
| POST | `/governance/versions` | Register a candidate model. Loads into memory as standby, computes SHA-256, reads shapes, sets `REGISTERED`. |
| POST | `/governance/versions/{id}/validate` | Validate candidate. Sets `VALIDATED` (or `VALIDATION_FAILED`). |
| POST | `/governance/versions/{id}/approve` | Approve validated model. Enforces dual-control: approver ≠ registrant. Sets `APPROVED`. |
| POST | `/governance/versions/{id}/reject` | Reject candidate. Sets `REJECTED`. |
| GET | `/governance/versions` | List all governed versions. |
| GET | `/governance/versions/{id}` | Fetch one version with validation report and status. |
| GET | `/governance/audit` | Full audit ledger (all events, ordered by seq). |
| GET | `/governance/audit/verify` | Verify hash chain; returns `{ok, lastSeq, message}`. |

### Example Governance Workflow

```bash
# 1. Alice registers a model candidate
curl -X POST "http://localhost:8081/governance/versions?versionId=v3&path=src/main/resources/models/model-v3.onnx&actor=alice&reason=v3-accuracy-upgrade"

# 2. Alice validates
curl -X POST "http://localhost:8081/governance/versions/v3/validate?actor=alice"

# 3. Alice attempts self-approval → 409 Conflict
curl -X POST "http://localhost:8081/governance/versions/v3/approve?actor=alice"

# 4. Bob approves → 200 OK
curl -X POST "http://localhost:8081/governance/versions/v3/approve?actor=bob&comment=qa-validated"

# 5. Swap succeeds (if assessment gate permits or is disabled)
curl -X POST "http://localhost:8081/admin/models/swap?versionId=v3"

# 6. Verify ledger
curl http://localhost:8081/governance/audit/verify
```

---

## Assessment API

Base path: `/governance/assessments` and `/governance/frameworks`

| Method | Endpoint | Description |
|---|---|---|
| POST | `/governance/assessments` | Start an assessment. Body: `{versionId, category, useCaseOverlay?, actor}`. Snapshots framework version. Returns `assessmentId`. |
| POST | `/governance/assessments/{id}/evidence` | Submit a metric value. Body: `{metricId, value?, valueString?, actor, evidenceRef?}`. Records provenance `SUBMITTED`. |
| POST | `/governance/assessments/{id}/evaluate` | Run computed evaluators, score, classify risk, update status. |
| GET | `/governance/assessments/{id}/report` | Full checkpoint breakdown with provenance and recommendations. |
| GET | `/governance/assessments` | List all assessments (newest first). |
| GET | `/governance/assessments/version/{versionId}` | Assessment history for a version. |
| GET | `/governance/frameworks` | List all category profiles with metrics, thresholds, and recommendations. |

### Example Assessment Workflow

```bash
# 1. Start assessment for a version
curl -X POST "http://localhost:8081/governance/assessments" \
  -H "Content-Type: application/json" \
  -d '{"versionId":"v1","category":"TRADITIONAL_ML","actor":"alice"}'
# Returns {"assessmentId": "a1b2c3d4-...", ...}

# 2. Evaluate (runs 4 auto-evaluators: file_integrity, model_loads,
#    latency_p99_ms, input_shape_match)
curl -X POST "http://localhost:8081/governance/assessments/{id}/evaluate"

# 3. Report — shows partial completeness (auto-evaluated only)
curl "http://localhost:8081/governance/assessments/{id}/report"
# Expected: completeness ~46.7%, status WARNING (submitted metrics missing),
#           risk HIGH (accuracy is CRITICAL and NOT_ASSESSED)

# 4. Submit external evidence
curl -X POST "http://localhost:8081/governance/assessments/{id}/evidence" \
  -H "Content-Type: application/json" \
  -d '{"metricId":"accuracy","value":0.95,"actor":"alice"}'
curl -X POST "http://localhost:8081/governance/assessments/{id}/evidence" \
  -H "Content-Type: application/json" \
  -d '{"metricId":"f1_score","value":0.91,"actor":"alice"}'
curl -X POST "http://localhost:8081/governance/assessments/{id}/evidence" \
  -H "Content-Type: application/json" \
  -d '{"metricId":"fairness_gap","value":0.02,"actor":"alice"}'

# 5. Re-evaluate
curl -X POST "http://localhost:8081/governance/assessments/{id}/evaluate"
# Expected: score 100%, completeness 100%, status PASS, risk LOW

# 6. Now a swap would pass the assessment gate (if enabled)
```

### Enabling the Assessment Gate

Edit `application.yml`:

```yaml
zdt:
  assessment:
    gate:
      enabled: true            # default: false
      warning-blocks: false    # WARNING assessments pass when false
```

Restart the app. Now an unassessed or failed model swap returns HTTP `409`:

```json
{
  "error": "swap_denied",
  "status": 409,
  "message": "critical metric missing: Validation Accuracy; submit evidence via POST /governance/assessments/{id}/evidence",
  "version_id": "v3",
  "reason": "critical metric missing"
}
```

---

## Model Administration API

Base path: `/admin/models`

| Method | Endpoint | Description |
|---|---|---|
| POST | `/admin/models/load?versionId={id}&path={path}` | Load ONNX model from disk into memory as standby (does not activate). |
| POST | `/admin/models/swap?versionId={id}` | Hot swap the active model to `{id}`. Sequential gates: Governance (always on) → Assessment (flag-gated). |
| GET | `/admin/models/current` | Returns current active model ID. |
| GET | `/admin/models/history` | Last 50 load/close events. |
| GET | `/admin/models/swaps` | Last 50 swap events with correlation IDs. |

---

## Inference API

Base path: `/infer`

| Method | Endpoint | Description |
|---|---|---|
| POST | `/infer` | Execute inference on the current active model. |
| POST | `/infer/slow?sleepMs={ms}` | Repeated inference loop for specified duration. Used for in-flight swap testing. |

### Request Format

```bash
curl -X POST http://localhost:8081/infer \
  -H "Content-Type: application/json" \
  -H "X-Request-Id: client-trace-01" \
  -d '{"shape":[1,1,28,28],"data":[0.0, 0.0, ... 784 floats ...]}'
```

### In-Flight Swap Handling (HTTP 503)

If an in-flight request was running on a model that gets evicted during hot
swap, the termination signal aborts the run cleanly and returns HTTP `503`:

```json
{
  "error": "model_version_retired",
  "status": 503,
  "message": "Model version v1 was retired while processing your request",
  "retired_version": "v1",
  "current_version": "v2",
  "retry_safe": true,
  "timestamp": "2026-11-01T04:15:05.123Z"
}
```

`Retry-After: 0` is included; clients can immediately retry against the new
active version. The abort typically completes in 150–1000 ms even for requests
scheduled to run for 10 seconds.

---

## Operational Dashboards

### Runtime Dashboard

- **URL:** http://localhost:8081/dashboard.html
- **Features:**
  - Live model status table (active requests, state, eviction flags).
  - Controls: load v1/v2, swap, fire fast/slow inference, chaos mode.
  - Charts: throughput, latency p50/p99, working set + NMT.
  - Live request ticker with per-request latency and status.
  - Hazard card documenting the T1 crash before/after (100% → 0%).

### Compliance Assessment Dashboard

- **URL:** http://localhost:8081/assessment.html
- **Features:**
  - Assessment list with score, completeness, risk, status.
  - New assessment form (version + category + actor).
  - Detail view: dual score banner (compliance AND completeness side by side,
    never one without the other), checkpoint cards, metric rows with status
    and provenance badges, recommendation text for failures.
  - Inline evidence submission for `NOT_ASSESSED` `SUBMITTED` metrics.
  - Re-evaluate button.
  - Footer renders `actorDisclaimer` and `riskDisclaimer` from the report DTO.

### Monitoring Endpoints

- `GET /api/dashboard/state` — aggregated snapshot (models, memory, counters).
- `GET /api/dashboard/live` — rolling 60-second metrics (RPS, p50/p95/p99,
  in-flight, recent ticker).
- `GET /actuator/health` — includes custom `model` indicator with current
  version state and quarantine count.
- `GET /actuator/health/liveness` and `/readiness` — Kubernetes probes.
- `GET /actuator/metrics` and `/actuator/prometheus` — Micrometer and
  Prometheus endpoints.

### Request Correlation

Requests pass through `CorrelationIdFilter`. If the client supplies an
`X-Request-Id` header, it is adopted; otherwise an 8-character ID is generated.
The correlation ID is echoed in the response header, mapped into SLF4J MDC as
`correlationId`, and included in audit events.

---

## Configuration and Persistence

Primary configuration: `ZDT-HS/src/main/resources/application.yml`

```yaml
server:
  port: 8081
  shutdown: graceful

zdt:
  model:
    drain-deadline-ms: 5000        # Quarantine trigger for stuck terminations
    watchdog-interval-ms: 500
    max-input-floats: 1000000
    max-request-bytes: 20971520
  inference:
    request-timeout-ms: 30000
  models:
    v1:
      path: src/main/resources/models/model-v1.onnx
    v2:
      path: src/main/resources/models/model-v2.onnx
  assessment:
    gate:
      enabled: false                # Toggle the assessment gate on/off
      warning-blocks: false         # WARNING status blocks swap when true
  cors:
    allowed-origins: "*"
```

### Database

- **H2 (default):** `./data/zdt-hs.mv.db`. Web console:
  http://localhost:8081/h2-console (user `sa`, no password).
- **PostgreSQL:** activate profile `postgres` with environment variables
  `DB_URL`, `DB_USER`, `DB_PASSWORD`.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres
```

---

## Testing

```bash
./mvnw test
```

**63 tests, 0 failures, ~18 s.** Coverage:

| Test class group | Count |
|---|---|
| `ZdtHsApplicationTests` | 1 |
| `GovernanceControllerTests` | 6 |
| `GovernanceIntegrationTests` | 8 |
| `FrameworkIntegrationTests` | 3 |
| `MetricStatusResolverTests` | 4 |
| `ComplianceScorerTests` | 5 |
| `RiskClassifierTests` | 5 |
| `CheckpointEvaluatorTests` | 5 |
| `AssessmentIntegrationTests` | 2 |
| `FileIntegrityEvaluatorTests` | 4 |
| `ModelLoadsEvaluatorTests` | 2 |
| `LatencyP99EvaluatorTests` | 2 |
| `ShapeCheckEvaluatorTests` | 3 |
| `AssessmentEvaluatorIntegrationTests` | 2 |
| `AssessmentGateTests` | 9 |
| `AssessmentGateIntegrationTests` | 2 |

Key invariants verified by tests:
- Metric status boundaries are inclusive at `warnBound` (PASS) and
  `failBound` (WARNING).
- `NOT_ASSESSED` never counts as PASS; it reduces completeness and elevates
  risk.
- Critical-metric `NOT_ASSESSED` → checkpoint `WARNING` (not `FAIL`); risk
  becomes `HIGH` (not `CRITICAL`).
- Compliance score is always paired with completeness.
- Assessment gate disabled → zero swap behavior change.
- T1c safety: swap during active inference → HTTP 503 in <1 s, zero native
  crashes.

---

## Experimentation Harnesses

The `harness/` directory contains diagnostic and benchmarking utilities:

- **`demo.ps1`** — End-to-end demo (governance, assessment, T1c swap).
- **`swap-loop.ps1`** — Continuous version-alternating stress.
- **`pinning-proof.ps1`** — Isolated in-flight pinning proof (T1c).
- **`test-state-machine.ps1`** — Legal and illegal transition tests.
- **`load-generator.ps1`** — Concurrent inference workload generator.
- **`snapshot.ps1`** — System memory and state capture.
- **`run-experiment.ps1`** — Orchestrated multi-terminal experiment runs.
- **`CloseDuringRunHarness.java`** / **`CloseRaceHarness.java`** — Forked-JVM
  crash reproduction harnesses. Used to prove the T1 finding: closing an
  `OrtSession` during `session.run()` crashes the JVM natively at 99–100% of
  trials inside a ~28 ms window. These harnesses drove the design of the
  current `setTerminate`-based state machine.

---

## Research Findings

The `findings/` directory contains empirical documentation of the design and
its hazards. Key documents:

| File | Content |
|---|---|
| `finding-T1-close-during-run-crash.md` | 1,400-trial crash characterization: 99–100% native crash rate on close-during-run; two distinct native signatures; root cause identified as check-then-act race in `OrtSession`. |
| `finding-T1b-terminate-fix-validated.md` | Harness-level fix validation: terminate-then-close achieves 0% failures at hazard-window delays. |
| `finding-T1c-application-level-validation.md` | Application-level fix validation: 965 ms mean abort, HTTP 503, zero crashes. |
| `finding-08-cost-of-bounded-eviction.md` | Measured cost of bounded eviction under mixed slow-request load (revised with workload caveat). |
| `finding-10-*` through `finding-12-*` | Scale-up experiments from MNIST (26 KB) to ResNet-50 (100 MB): ~17,000× session footprint amplification. |
| `stage-2-summary.md`, `stage-3-summary.md` | Full experimental results across three protocols × three workloads × two model scales. |

The T1 finding — the discovery that the naive refcount-only retirement path
crashes the JVM at the native boundary — is the project's central contribution.
The `setTerminate`-based state machine documented above is the validated fix.
All findings are reproducible from the `harness/` scripts on any machine with
JDK 21+ and the models in `src/main/resources/models/`.

---

## Honest Limitations

- **Actor identity is self-asserted.** No JWT, SSO, or authentication layer is
  implemented. In production this would be populated from the authenticated
  principal.
- **Risk class is an internal rating.** The `LOW`/`MEDIUM`/`HIGH`/`CRITICAL`
  scale is derived from configurable rules. It is **not** SR 11-7, EU AI Act,
  NIST AI RMF, or other regulatory compliance classification. Legal and domain
  review would be required for such claims.
- **The audit log is tamper-evident within the database.** A privileged admin
  could rewrite the entire chain. External anchoring is required for full
  tamper-proofing.
- **Assessment metrics have honest provenance gaps.** The platform can compute
  file integrity, model loads, latency, throughput, memory, and shape
  compatibility. It cannot compute accuracy, F1, fairness gaps, hallucination
  rate, toxicity, prompt injection resistance, or FID — those arrive as
  `SUBMITTED` evidence from external pipelines. The system surfaces
  `NOT_ASSESSED` explicitly rather than fabricating results.
- **The T1 hazard window is measured on Windows / JDK 26.** Cross-platform
  reproduction (Linux, JDK 21) is future work.
- **All model sizes tested are ≤ 102 MB (ResNet-50).** Production models can
  be 500 MB – 2 GB. The scaling trend is clear; extrapolation is not
  measurement.
- **The `input_shape_match` evaluator returns `NOT_ASSESSED` for legacy
  bootstrapped models** whose shapes were not recorded at registration. This is
  correct behavior (evidence missing), not a bug.
```

---
