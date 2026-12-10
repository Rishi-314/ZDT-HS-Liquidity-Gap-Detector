# End-to-End System Integration Flow

This document traces the complete runtime flow across all four members' subsystems: **Input Data -> ML Prediction -> Model Governance & Hot Swapping -> Hardware Monitoring & Self-Healing -> Dashboard & APIs**.

---

## 1. System Architecture Diagram

```mermaid
flowchart TB
    subgraph M4["Member 4: APIs, Filters & Web Consoles"]
        UI["Web Consoles (index, dashboard, models, hardware, benchmark, assessment, audit)"]
        CTRL["REST & SSE Controllers (Inference, Admin, Liquidity, Governance, Assessment, Hardware, Benchmark, Dashboard)"]
        ERR["GlobalExceptionHandler & ZdtConfig"]
    end

    subgraph M3["Member 3: Observability, Hardware & Benchmarking"]
        FILT["CorrelationIdFilter & RequestTrackingFilter"]
        HW["HardwareMonitoringService (LHM / OS Probes)"]
        SH["SelfHealingService (Hysteresis 78C / 68C)"]
        G3["HardwareSafetyGate (Gate 3)"]
        BENCH["BenchmarkService vs ConventionalHotSwapEngine"]
    end

    subgraph M2["Member 2: Liquidity Gap Detector & Inference"]
        FE["LiquidityFeatureEngine ([1, 15, 10] Tensor)"]
        SR["SpectralRouter (DFT Regime Classifier)"]
        LMS["LiquidityMonitorService"]
        INF["InferenceService (OrtSession.run)"]
    end

    subgraph M1["Member 1: ZDT-HS Core, Lifecycle & Governance"]
        NVM["NaiveVersionManager (AtomicReference + Watchdog)"]
        MV["ModelVersion (Lease Refcount + setTerminate)"]
        G1["GovernanceGate (Gate 1: Dual Control)"]
        G2["AssessmentGate (Gate 2: Score >= 70%)"]
        AE["AssessmentEngine & Evaluators"]
        AUD["AuditWriter & AuditVerifier (SHA-256 Chain)"]
    end

    UI -->|HTTP / SSE| FILT
    FILT --> CTRL
    CTRL --> INF
    CTRL --> LMS
    CTRL --> NVM
    CTRL --> AE
    CTRL --> HW
    CTRL --> BENCH

    LMS --> FE
    LMS --> SR
    LMS --> INF
    INF -->|acquireCurrent / acquireVersion| NVM
    NVM --> MV

    NVM -->|swapTo| G1
    NVM -->|swapTo| G2
    NVM -->|swapTo| G3

    HW -->|telemetry snapshot| SH
    SH -->|swapToSelfHealing| NVM
    SH -->|setThermalFallback| LMS

    G1 --> AUD
    G2 --> AUD
    G3 --> AUD
    SH --> AUD
    NVM --> AUD
```

---

## 2. End-to-End Request & Hot-Swap Sequence

```mermaid
sequenceDiagram
    autonumber
    participant Client as Client / UI (M4)
    participant Filter as Tracking & MDC Filters (M3)
    participant Liq as LiquidityMonitorService (M2)
    participant Router as SpectralRouter & FeatureEngine (M2)
    participant Inf as InferenceService (M2)
    participant Mgr as NaiveVersionManager (M1)
    participant Gates as Three-Gate Pipeline (M1 & M3)
    participant HW as SelfHealingService (M3)
    participant Audit as AuditWriter (M1)

    Note over Client,Audit: 1. Real-Time Liquidity Prediction Flow
    Client->>Filter: POST /api/liquidity/detect
    Filter->>Liq: detect(sampleIndex, scenario, ...)
    Liq->>Router: ingestSample() -> prepareSequence() [1,15,10]
    Router-->>Liq: RoutingDecision (e.g., tcn / rnn / lstm / hybrid)
    Liq->>Inf: inferVersion(versionId, tensor, [1,15,10])
    Inf->>Mgr: acquireVersion(versionId) -> ModelVersion.Lease
    Mgr-->>Inf: Lease (activeRequests++)
    Inf->>Inf: OrtSession.run(inputs) -> softmaxClass1(logits)
    Inf-->>Liq: float[] logits (finally: lease.release())
    Liq-->>Client: 200 OK {decision: GAP/NO GAP, aiProbability, latencyMs}

    Note over Client,Audit: 2. Governed Zero-Downtime Hot Swap Flow
    Client->>Mgr: POST /admin/models/swap?versionId=v2 (via AdminController)
    Mgr->>Gates: Gate 1 GovernanceGate (APPROVED & two-person check)
    Mgr->>Gates: Gate 2 AssessmentGate (score >= 70%, no CRITICAL missing)
    Mgr->>Gates: Gate 3 HardwareSafetyGate (temp < 80C & RAM headroom)
    Gates->>Audit: Append *_APPROVED / *_DENIED (SHA-256 chained)
    Mgr->>Mgr: currentVersionId.getAndSet(v2)
    Mgr->>Mgr: oldVersion.markForEviction() -> setTerminate(true)
    Note right of Mgr: Watchdog (500ms) closes drained session or quarantines on deadline

    Note over Client,Audit: 3. Autonomous Thermal Self-Healing Flow
    HW->>HW: CPU Temp >= 78C (or peak >= 80C)
    HW->>Mgr: swapToSelfHealing("v1-int8", "SELF_HEALING_INT8")
    HW->>Liq: setThermalFallback(true, "liquidity-tcn-int8", reason)
    HW->>Audit: Append SELF_HEALING_INT8_FALLBACK
```

---

## 3. Data & Persistence Integration

| Subsystem | Writes To | Reads From | Consumer / UI |
|---|---|---|---|
| **Member 1 (Lifecycle & Governance)** | `model_versions`, `swap_events`, `governed_versions`, `audit_events`, `gov_*` tables | `governed_versions`, `gov_assessment`, `gov_framework_profile` | `models.html`, `assessment.html`, `audit.html` |
| **Member 2 (Liquidity & Inference)** | `liquidity_detections`, `model_change_events` | `data/sample_data.csv`, `models/*.onnx`, `governed_versions` | `index.html`, `/api/liquidity/monitor/stream` |
| **Member 3 (Hardware & Benchmark)** | `benchmark-results/<runId>/*`, `audit_events` (via `AuditWriter`) | LHM HTTP JSON (`:8085/data.json`), OS MXBeans, `RequestTrackingFilter` | `hardware.html`, `benchmark.html`, `/actuator/prometheus` |
| **Member 4 (Dashboard & APIs)** | Delegates writes to M1/M2/M3 services | Aggregates `NaiveVersionManager`, `RequestTrackingFilter`, `SelfHealingService`, `jcmd` NMT | `dashboard.html`, `/api/dashboard/stream` |

---

## 4. Cross-Member Contract Summary

1. **M2 -> M1 (`InferenceService` -> `NaiveVersionManager`):** Member 2 never touches `OrtSession.close()`. It acquires a `ModelVersion.Lease`, passes `lease.getRunOptions()` on slow paths, catches `OrtException`/`IllegalStateException` on retired versions, converts them to `ModelRetiredException` (`503` + `Retry-After: 0`), and always calls `lease.release()` in `finally`.
2. **M1 <-> M3 (`NaiveVersionManager` <-> `HardwareSafetyGate` / `SelfHealingService`):** Member 1's `executeSwap()` invokes Member 3's `HardwareSafetyGate.assertCanSwap()`, and Member 1's watchdog calls `HardwareMonitoringService.getEffectiveDrainDeadlineMs()` to scale drain deadlines by CPU clock ratio. Conversely, Member 3's `SelfHealingService` calls `NaiveVersionManager.swapToSelfHealing()`.
3. **M3 -> M2 (`SelfHealingService` -> `LiquidityMonitorService`):** Under thermal or RAM pressure, Member 3 invokes `liquidityService.setThermalFallback(true, "liquidity-tcn-int8", reason)` and restores FP32 routing when cooled below `68.0 °C`.
4. **M4 -> M1, M2, M3 (Controllers -> Services):** Member 4's controllers contain zero business logic; they validate HTTP inputs, delegate to M1/M2/M3 services, stream SSE snapshots, and rely on `GlobalExceptionHandler` for uniform JSON error envelopes.
