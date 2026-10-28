# ZDT-HS (Zero Downtime Hot Swapping)

ZDT-HS is a high-reliability Java service for executing ONNX machine learning inference while loading, validating, and switching model versions in production without downtime or JVM crashes.

It pairs an ONNX Runtime lifecycle manager (featuring lease-based reference counting, cooperative cancellation via `RunOptions.setTerminate`, and watchdog quarantine) with a strict Model Governance Gate and a cryptographically verifiable SHA-256 audit ledger. Operational state, memory metrics (heap, non-heap, working set, and JVM Native Memory Tracking), and latency distributions are exposed via a live web dashboard and Spring Boot Actuator.

---

## Table of Contents

- [Core Architecture](#core-architecture)
  - [Model Lifecycle State Machine](#model-lifecycle-state-machine)
  - [Model Governance & Dual-Control Gate](#model-governance--dual-control-gate)
  - [Cryptographic Audit Ledger](#cryptographic-audit-ledger)
- [Technology Stack](#technology-stack)
- [Repository Structure](#repository-structure)
- [Prerequisites](#prerequisites)
- [Build and Execution](#build-and-execution)
- [Model Governance API](#model-governance-api)
- [Model Administration API](#model-administration-api)
- [Inference API](#inference-api)
- [Operational Dashboard and Observability](#operational-dashboard-and-observability)
- [Configuration and Persistence](#configuration-and-persistence)
- [Experimentation and Test Harnesses](#experimentation-and-test-harnesses)

---

## Core Architecture

### Model Lifecycle State Machine

Each loaded model version progresses through a thread-safe lifecycle managed by `NaiveVersionManager` and `ModelVersion`:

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

1. **Lease Reference Counting:** Incoming requests acquire an auto-closeable `ModelVersion.Lease`. If the model is not in `ACTIVE` state, the acquire fails immediately.
2. **Cooperative Cancellation:** During a swap, the outgoing version transitions to `DRAINING` and then `TERMINATING`. The service fires `RunOptions.setTerminate(true)` on native ONNX execution. In-flight runs abort cleanly and return an HTTP `503 Service Unavailable` with `retry_safe: true`.
3. **Quarantine Protection:** A background watchdog sweeps active models every 500 ms. If a terminating model fails to drain within the configured drain deadline (default `5000` ms) due to hung inferences, it transitions to `QUARANTINED`. Its native session is intentionally leaked rather than closed while threads are executing native code, eliminating native segmentation faults and JVM crashes.

### Model Governance & Dual-Control Gate

Models can be placed under formal governance before being eligible for hot swapping:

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

- **Separation of Duty (Dual Control):** Self-approval is rejected (`409 Conflict`). The actor approving a version must differ from the registrant.
- **Swap Gating (`GovernanceGate`):** Swapping to an unapproved governed model fails with HTTP `409 Conflict` (`swap_denied`). Unregistered legacy models remain swappable for backward compatibility.
- **Startup Auto-Bootstrap:** At startup, configured models (e.g. `v1`, `v2`) are loaded and auto-bootstrapped as `APPROVED` with actor `system:bootstrap`.

### Cryptographic Audit Ledger

All governance actions and runtime swap events are written to an append-only audit trail (`audit_events` table) using a tamper-evident SHA-256 hash chain:

$$\text{hash}_n = \text{SHA-256}(\text{prevHash} \parallel \text{seq} \parallel \text{timestamp} \parallel \text{eventType} \parallel \text{versionId} \parallel \text{actor} \parallel \text{correlationId} \parallel \text{payload})$$

- Sequence begins at `seq = 1` with `prevHash` set to 64 zeros (`0000...0000`).
- Integrity can be verified at any time via `GET /governance/audit/verify`, which detects sequence gaps, invalid hashes, or modified payloads.

---

## Technology Stack

- **Runtime & Language:** Java 21+
- **Framework:** Spring Boot 4.0.8 (Spring Web MVC, Spring Data JPA, Actuator)
- **Inference Engine:** Microsoft ONNX Runtime 1.19.2
- **Data Persistence:** Spring Data JPA / Hibernate 7, H2 Database (default file-backed) and PostgreSQL
- **Serialization:** Jackson 3 (`tools.jackson`)
- **Metrics & Observability:** Micrometer, Prometheus Actuator endpoint, JVM Native Memory Tracking (NMT)
- **Frontend Dashboard:** Vanilla HTML5, CSS3, ES6 JavaScript, and Chart.js 4.4.1

---

## Repository Structure

```
ZDT-HS/
├── README.md                           # Project documentation (this file)
├── findings/                           # Empirical research findings, benchmarks, and crash analyses
└── ZDT-HS/                             # Maven application root
    ├── pom.xml                         # Project dependencies and NMT build configuration
    ├── mvnw / mvnw.cmd                 # Maven wrapper scripts
    ├── data/                           # Default file-backed H2 database storage
    ├── harness/                        # PowerShell benchmark, load generation, and experiment scripts
    │   ├── demo.ps1                    # Interactive end-to-end demonstration script
    │   ├── load-generator.ps1          # Concurrent inference workload generator
    │   ├── pinning-proof.ps1           # Verification script for in-flight lease pinning
    │   ├── run-experiment.ps1          # Automated test execution pipeline
    │   ├── snapshot.ps1                # System and memory snapshot extractor
    │   ├── swap-loop.ps1               # Rapid repeated swap stress tester
    │   └── test-state-machine.ps1      # Lifecycle state transition test suite
    └── src/
        ├── main/
        │   ├── java/com/EDI/ZDT_HS/
        │   │   ├── ZdtHsApplication.java         # Application entry point and startup bootstrapper
        │   │   ├── admin/                        # AdminController (runtime load, swap, history)
        │   │   ├── config/                       # ZdtConfig (@ConfigurationProperties)
        │   │   ├── dashboard/                    # DashboardController (system state & live ticker)
        │   │   ├── domain/                       # JPA entities & enums (GovernanceStatus, AuditEventEntity)
        │   │   ├── error/                        # GlobalExceptionHandler (standardized error envelopes)
        │   │   ├── governance/                   # GovernanceController, Service, Gate, AuditWriter & Verifier
        │   │   ├── inference/                    # InferenceController, InferenceService
        │   │   ├── lifecycle/                    # ModelVersion, NaiveVersionManager, test child runners
        │   │   ├── observability/                # CorrelationIdFilter, ModelHealthIndicator, RequestTrackingFilter
        │   │   ├── repository/                   # Spring Data JPA repositories
        │   │   └── service/                      # ModelHistoryService
        │   └── resources/
        │       ├── application.yml               # Default application configuration
        │       ├── application.yaml              # Alternative application profile
        │       ├── application-postgres.yml      # PostgreSQL datasource profile
        │       ├── static/dashboard.html         # Live operations monitoring dashboard
        │       └── models/                       # Sample ONNX models
        │           ├── model-v1.onnx             # MNIST classifier (v1)
        │           ├── model-v2.onnx             # MNIST classifier (v2)
        │           ├── model-v3.onnx             # Standby test model
        │           ├── model-rest-v4.onnx        # REST test model
        │           └── resnet50.onnx             # ResNet-50 vision model (~102 MB)
        └── test/                                 # Spring Boot integration & controller tests
```

---

## Prerequisites

- **Java Development Kit (JDK):** Version 21 or later.
- **Maven:** Version 3.9+ (or use the provided `mvnw` wrapper inside `ZDT-HS/`).
- **Operating System:** Platform independent; Windows with `jcmd` and PowerShell recommended for full dashboard NMT and experiment harness execution.

---

## Build and Execution

From the project root, navigate to the `ZDT-HS` application directory:

```bash
cd ZDT-HS
```

### Build

```bash
./mvnw clean package
```

*(On Windows Command Prompt or PowerShell, use `mvnw.cmd clean package` or `mvn clean package`)*

### Run

```bash
./mvnw spring-boot:run
```

By default, the server binds to port `8081`. At startup:
1. Pre-configured models (`v1` and `v2`) are loaded from `src/main/resources/models/`.
2. Both models are registered and auto-bootstrapped as `APPROVED` by `system:bootstrap`.
3. The first model (`v1`) is activated as current.

### Run Unit and Integration Tests

```bash
./mvnw test
```

---

## Model Governance API

Base path: `/governance`

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/governance/versions` | Register a new ONNX model candidate. Loads model into runtime memory as standby, inspects tensor shapes, computes SHA-256 hash, and sets status to `REGISTERED`. |
| `POST` | `/governance/versions/{id}/validate` | Validate candidate model. Verifies model session is loaded and responsive. Sets status to `VALIDATED` (or `VALIDATION_FAILED`). |
| `POST` | `/governance/versions/{id}/approve` | Approve a validated model for deployment. Enforces dual-control separation of duty (approver cannot equal registrant). Sets status to `APPROVED`. |
| `POST` | `/governance/versions/{id}/reject` | Reject a candidate model. Sets status to `REJECTED`. |
| `GET` | `/governance/versions` | List all governed model versions in descending order of registration. |
| `GET` | `/governance/versions/{id}` | Retrieve details, validation report, and current governance status of a version. |
| `GET` | `/governance/audit` | Fetch the full sequential audit ledger. |
| `GET` | `/governance/audit/verify` | Verify cryptographic hash chain integrity and sequence consistency. |

### Example Governance Workflow

```bash
# 1. Alice registers a new model candidate
curl -X POST "http://localhost:8081/governance/versions?versionId=v3&path=src/main/resources/models/model-v3.onnx&actor=alice&reason=v3-accuracy-upgrade"

# 2. Alice (or automated CI) triggers validation
curl -X POST "http://localhost:8081/governance/versions/v3/validate?actor=alice"

# 3. Alice attempts self-approval (fails with 409 Conflict)
curl -X POST "http://localhost:8081/governance/versions/v3/approve?actor=alice&comment=looks+good"

# 4. Bob approves the version (succeeds)
curl -X POST "http://localhost:8081/governance/versions/v3/approve?actor=bob&comment=qa-validated"

# 5. Model is now eligible to be swapped into active service
curl -X POST "http://localhost:8081/admin/models/swap?versionId=v3"

# 6. Verify ledger integrity
curl http://localhost:8081/governance/audit/verify
```

---

## Model Administration API

Base path: `/admin/models`

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/admin/models/load?versionId={id}&path={path}` | Load an ONNX model from the filesystem into runtime memory without activating it. |
| `POST` | `/admin/models/swap?versionId={id}` | Hot swap the active model to `{id}`. Validates governance approval via `GovernanceGate` and initiates eviction of the previous model. |
| `GET` | `/admin/models/current` | Returns the ID of the currently active model. |
| `GET` | `/admin/models/history` | Returns the 50 most recent model version load and close events from database history. |
| `GET` | `/admin/models/swaps` | Returns the 50 most recent swap events, including timestamps and correlation IDs. |

### Governance Rejection on Swap

If a model is registered but has not achieved `APPROVED` status, `/admin/models/swap` rejects the request with HTTP `409 Conflict`:

```json
{
  "error": "swap_denied",
  "status": 409,
  "message": "Governance status is REGISTERED; expected APPROVED",
  "version_id": "v3",
  "reason": "Governance status is REGISTERED; expected APPROVED",
  "timestamp": "2026-10-28T04:15:00.000Z"
}
```

---

## Inference API

Base path: `/infer`

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/infer` | Execute inference on the currently active model. |
| `POST` | `/infer/slow?sleepMs={milliseconds}` | Execute repeated inference in a loop for the specified duration (default `5000` ms) before returning. Useful for testing swaps under in-flight load. |

### Request Format

Both endpoints accept a JSON body containing the tensor array and its dimensions:

```bash
curl -X POST http://localhost:8081/infer \
  -H "Content-Type: application/json" \
  -H "X-Request-Id: client-trace-01" \
  -d '{
    "shape": [1, 1, 28, 28],
    "data": [0.0, 0.0, ... 784 floats ...]
  }'
```

### In-Flight Swap Handling (HTTP 503)

If an in-flight request was running on a model that gets evicted during hot swapping, the termination signal aborts the run cleanly and returns HTTP `503 Service Unavailable`:

```json
{
  "error": "model_version_retired",
  "status": 503,
  "message": "Model version v1 was retired while processing your request",
  "retired_version": "v1",
  "current_version": "v2",
  "retry_safe": true,
  "timestamp": "2026-10-28T04:15:05.123Z"
}
```
Response header `Retry-After: 0` is included; clients can immediately retry against the new active version.

---

## Operational Dashboard and Observability

### Web Dashboard

- **URL:** [http://localhost:8081/dashboard.html](http://localhost:8081/dashboard.html)
- **Features:**
  - Real-time model status table: active requests, eviction status, model state.
  - Controls: Hot-swap buttons (`v1` / `v2`), load generator triggers, slow query generators.
  - Metrics: JVM heap/non-heap memory, OS working set, NMT committed memory, latency percentiles ($p_{50}, p_{95}, p_{99}$), request rates.
  - Live request ticker with latency breakdown and HTTP status codes.

### Monitoring & Actuator Endpoints

- `GET /api/dashboard/state` — Aggregated snapshot of models, memory, lifecycle counters, working set, and NMT.
- `GET /api/dashboard/live` — Rolling 60-second window metrics (RPS, $p_{50}/p_{95}/p_{99}$ latencies, in-flight requests, recent log ticker).
- `GET /actuator/health` — Application health including custom `model` health indicator with current version state and count of quarantined models.
- `GET /actuator/health/liveness` & `GET /actuator/health/readiness` — Kubernetes liveness and readiness probes.
- `GET /actuator/metrics` & `GET /actuator/prometheus` — Micrometer metrics and Prometheus scrape endpoint.

### Request Correlation

Requests pass through `CorrelationIdFilter`. If the client supplies an `X-Request-Id` header, it is adopted; otherwise an 8-character ID is generated. The correlation ID is returned in the `X-Request-Id` response header, mapped into SLF4J `MDC` under key `correlationId`, and logged across all entries.

---

## Configuration and Persistence

Configuration is located in `ZDT-HS/src/main/resources/application.yml`:

```yaml
server:
  port: 8081
  shutdown: graceful

zdt:
  model:
    drain-deadline-ms: 5000       # Time before retiring model is quarantined
    watchdog-interval-ms: 500     # Eviction watchdog check interval
    max-input-floats: 1000000     # Maximum input tensor size
    max-request-bytes: 20971520   # Maximum HTTP payload (20 MiB)
  inference:
    request-timeout-ms: 30000     # Maximum execution timeout
  models:
    v1:
      path: src/main/resources/models/model-v1.onnx
    v2:
      path: src/main/resources/models/model-v2.onnx
  cors:
    allowed-origins: "*"
```

### Database Persistence

- **H2 (Default):** Persists metadata to `./data/zdt-hs.mv.db`.
  - H2 Web Console: [http://localhost:8081/h2-console](http://localhost:8081/h2-console)
  - JDBC URL: `jdbc:h2:file:./data/zdt-hs;AUTO_SERVER=TRUE`
  - User: `sa`, Password: `""` (empty)
- **PostgreSQL:** Activate the `postgres` Spring profile:

```bash
DB_URL=jdbc:postgresql://localhost:5432/zdths \
DB_USER=zdths \
DB_PASSWORD=zdths \
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres
```

On Windows PowerShell:
```powershell
$env:DB_URL="jdbc:postgresql://localhost:5432/zdths"
$env:DB_USER="zdths"
$env:DB_PASSWORD="your-password"
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres
```

---

## Experimentation and Test Harnesses

The `harness/` directory contains automated test suites and diagnostic utilities:

- **Interactive Demo (`demo.ps1`):** End-to-end demonstration exercising model loading, continuous background inference, hot swapping, cooperative retirement, and audit verification.
- **Continuous Swap Loop (`swap-loop.ps1`):** Alternates active versions under continuous load to stress session recycling.
- **Lease Pinning Validation (`pinning-proof.ps1`):** Proves that models held by long-running queries cannot be prematurely freed.
- **State Machine Suite (`test-state-machine.ps1`):** Validates all legal and illegal governance state transitions.
- **Crash Reproduction Harnesses (`CloseDuringRunHarness.java`, `CloseRaceHarness.java`):** Standalone harnesses used to evaluate native ONNX session closure safety vs `setTerminate` across concurrent child JVM trials.
- **Empirical Findings (`findings/`):** Detailed experiment notes, memory scaling curves, and JVM crash post-mortems documenting the evolution from unsafe closing to the current zero-downtime architecture.
