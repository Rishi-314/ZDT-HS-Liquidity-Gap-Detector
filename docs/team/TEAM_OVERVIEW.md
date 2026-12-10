# Team Overview & Code Ownership Matrix

This document defines the 4-member division of the **ZDT-HS + Liquidity Gap Detector** repository. Ownership is **strictly non-overlapping**: every source file has exactly one primary owner, and workloads are balanced by architectural and algorithmic complexity rather than raw file count.

---

## 1. System Summary

ZDT-HS is a Spring Boot 4 (`Java 21`) and ONNX Runtime (`1.19.2`) platform that solves two core problems:
1. **Native Crash-Free Hot Swapping (`ZDT-HS`):** Prevents `EXCEPTION_ACCESS_VIOLATION` crashes caused by calling `OrtSession.close()` while `session.run()` is active on another thread, using lease-pinned reference counting (`ModelVersion.Lease`), cooperative cancellation (`OrtSession.RunOptions.setTerminate(true)`), and an eviction watchdog with bounded `QUARANTINED` fallback.
2. **Governed, Self-Healing ML Serving (`Liquidity Gap Detector`):** Serves four ONNX liquidity models (`liquidity-tcn`, `liquidity-rnn`, `liquidity-lstm`, `liquidity-hybrid`) plus INT8 fallbacks (`liquidity-tcn-int8`, `v1-int8`), routed dynamically by a DFT-based `SpectralRouter`, gated by Three-Gate Admission Control (`GovernanceGate`, `AssessmentGate`, `HardwareSafetyGate`), protected by autonomous thermal/RAM self-healing (`SelfHealingService`), and recorded in a tamper-evident SHA-256 audit ledger.

---

## 2. Four-Member Ownership Division

| Member | Role & Domain | Core Responsibilities | Primary Packages / Directories |
|---|---|---|---|
| **Member 1** | **ZDT-HS Core, Lifecycle & Governance** | Lease-pinned `ModelVersion` state machine, `NaiveVersionManager` hot-swap & watchdog, dual-control `GovernanceService`, `AssessmentEngine`, `GovernanceGate`, `AssessmentGate`, and SHA-256 `AuditWriter`/`AuditVerifier`. | `lifecycle/`, `governance/`, `assessment/` (except controllers), `domain/`, `repository/`, `service/` |
| **Member 2** | **Liquidity Gap Detector, ML & ONNX Inference** | Orderbook feature engineering (`LiquidityFeatureEngine`), DFT market-regime routing (`SpectralRouter`), ONNX tensor execution (`InferenceService`), multi-model ensemble comparison & drift detection (`LiquidityMonitorService`), and ONNX model artifacts. | `liquidity/` (except `LiquidityController`), `inference/` (except `InferenceController`), `resources/models/`, `resources/data/` |
| **Member 3** | **Hardware Monitoring, Reliability & Benchmarking** | Live thermal/clock/RAM telemetry (`HardwareMonitoringService`), `HardwareSafetyGate`, hysteresis-controlled INT8 self-healing (`SelfHealingService`), observability filters/health (`observability/`), `BenchmarkService` vs. `ConventionalHotSwapEngine`, and PowerShell harnesses. | `hardware/` (except `HardwareMonitoringController`), `observability/`, `benchmark/` (except `BenchmarkController`), `harness/` |
| **Member 4** | **Backend APIs, Frontend, Dashboard & Integration** | All REST/SSE controllers (`Admin`, `Inference`, `Governance`, `Assessment`, `Framework`, `HardwareMonitoring`, `Liquidity`, `Benchmark`, `Dashboard`), `GlobalExceptionHandler`, `ZdtConfig`, `ZdtHsApplication`, and all 7 web consoles (`static/`). | `admin/`, `dashboard/`, `error/`, `config/`, `ZdtHsApplication.java`, all `*Controller.java`, `resources/static/`, `application*.yml` |

---

## 3. Strict File-Level Ownership Matrix

### Member 1 — ZDT-HS Core, Lifecycle & Governance
- **Lifecycle & Harnesses:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/lifecycle/ModelVersion.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/lifecycle/NaiveVersionManager.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/lifecycle/CloseDuringRunHarness.java`, `CloseDuringRunChild.java`, `CloseRaceHarness.java`, `CloseRaceChild.java`
- **Governance & Audit:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/GovernanceService.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/GovernanceGate.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/GovernanceTransitions.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/AuditWriter.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/AuditVerifier.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/SwapDeniedException.java`, `VersionNotFoundException.java`
- **Assessment & Persistence:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/assessment/service/*` (`AssessmentGate`, `AssessmentService`, `AssessmentEngine`, `CheckpointEvaluator`, `ComplianceScorer`, `FrameworkProfileSeeder`, `MetricStatusResolver`, `RiskClassifier`)
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/assessment/evaluator/*` (`MetricEvaluator`, `FileIntegrityEvaluator`, `ModelLoadsEvaluator`, `ShapeCheckEvaluator`, `LatencyP99Evaluator`)
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/assessment/domain/*`, `assessment/repository/*`, `assessment/config/AssessmentGateProperties.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/domain/*`, `repository/*`, `service/ModelHistoryService.java`
- **Tests:** `GovernanceIntegrationTests.java`, `AssessmentGateIntegrationTests.java`, `AssessmentIntegrationTests.java`, `CheckpointEvaluatorTests.java`, `ComplianceScorerTests.java`, `FrameworkIntegrationTests.java`, `MetricStatusResolverTests.java`, `RiskClassifierTests.java`, `AssessmentEvaluatorIntegrationTests.java`, `FileIntegrityEvaluatorTests.java`, `LatencyP99EvaluatorTests.java`, `ModelLoadsEvaluatorTests.java`, `ShapeCheckEvaluatorTests.java`, `AssessmentGateTests.java`.

### Member 2 — Liquidity Gap Detector, ML & ONNX Inference
- **Liquidity Pipeline:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityFeatureEngine.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/SpectralRouter.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityMonitorService.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityDetectionEntity.java`, `ModelChangeEventEntity.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityDetectionRepository.java`, `ModelChangeEventRepository.java`
- **Inference Engine:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/inference/InferenceService.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/inference/ModelRetiredException.java`, `ModelRetiredExceptionHandler.java`
- **Models & Data:**
  - `ZDT-HS/src/main/resources/models/*.onnx` (`liquidity-tcn`, `liquidity-tcn-int8`, `liquidity-rnn`, `liquidity-lstm`, `liquidity-hybrid`, `model-v1`, `model-v1-int8`, `model-v2`, `model-v3`, `model-rest-v4`, `resnet50`)
  - `ZDT-HS/src/main/resources/data/sample_data.csv`
- **Tests:** `LiquidityIntegrationTests.java`.

### Member 3 — Hardware Monitoring, Reliability & Benchmarking
- **Hardware & Self-Healing:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/HardwareMonitoringService.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/HardwareSafetyGate.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/SelfHealingService.java`
- **Observability:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/observability/CorrelationIdFilter.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/observability/RequestTrackingFilter.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/observability/ModelHealthIndicator.java`
- **Benchmarking & Harnesses:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/BenchmarkService.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/ConventionalHotSwapEngine.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/BenchmarkMetricsCollector.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/BenchmarkModels.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/BenchmarkReportWriter.java`
  - `ZDT-HS/harness/*.ps1`
- **Tests:** `HardwareMonitoringServiceTest.java`, `HardwareMonitoringIntegrationTest.java`, `PipelineLifecycleIntegrationTests.java`, `BenchmarkIntegrationTests.java`.

### Member 4 — Backend APIs, Frontend, Dashboard & Integration
- **Bootstrap, Config & Error Handling:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/ZdtHsApplication.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/config/ZdtConfig.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/error/GlobalExceptionHandler.java`
  - `ZDT-HS/src/main/resources/application.yml`, `application.yaml`, `application-postgres.yml`
- **REST & SSE Controllers:**
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/admin/AdminController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/inference/InferenceController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/GovernanceController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/assessment/controller/AssessmentController.java`, `FrameworkController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/hardware/HardwareMonitoringController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/benchmark/BenchmarkController.java`
  - `ZDT-HS/src/main/java/com/EDI/ZDT_HS/dashboard/DashboardController.java`
- **Frontend Web Consoles:**
  - `ZDT-HS/src/main/resources/static/index.html`, `dashboard.html`, `models.html`, `hardware.html`, `benchmark.html`, `assessment.html`, `audit.html`
  - `ZDT-HS/src/main/resources/static/css/zdt-design.css`
  - `ZDT-HS/src/main/resources/static/js/zdt-ui.js`
- **Tests:** `ZdtHsApplicationTests.java`, `GovernanceControllerTests.java`, plus new controller `MockMvc` tests.

---

## 4. Workload Balance Justification

| Member | Algorithmic / Concurrency Complexity | Stateful / Persistence Surface | Integration Surface |
|---|---|---|---|
| **Member 1** | Lock-free CAS state machine, lease refcounting, watchdog quarantine, SHA-256 hash chaining | 11 JPA entities & repositories, pessimistic DB locking (`lockLatest()`) | Gates called by `NaiveVersionManager` & `LiquidityMonitorService` |
| **Member 2** | 10-feature rolling orderbook math, Hanning-window DFT spectral analysis, ONNX tensor marshaling | 2 JPA entities (`LiquidityDetectionEntity`, `ModelChangeEventEntity`), 11 ONNX models | Calls `InferenceService` & `NaiveVersionManager`; receives thermal fallback from Member 3 |
| **Member 3** | OS/LHM sensor polling, thermal slope prediction, hysteresis self-healing, multi-threaded benchmark runner | In-memory ring buffers, file-based benchmark reports (`JSON`/`MD`/`CSV`) | Drives `NaiveVersionManager.swapToSelfHealing()` and `LiquidityMonitorService.setThermalFallback()` |
| **Member 4** | 9 REST/SSE controllers, NMT/Working-Set process probing (`jcmd`), 60s telemetry ring buffer | `application*.yml` configuration, frontend state across 7 consoles | Entry point for all HTTP clients, UIs, and Prometheus/Actuator consumers |

---

## 5. Individual Learning Guides & Execution Plan

- [Member 1 Guide — ZDT-HS Core, Lifecycle & Governance](MEMBER_1_GUIDE.md)
- [Member 2 Guide — Liquidity Gap Detector, ML & ONNX Inference](MEMBER_2_GUIDE.md)
- [Member 3 Guide — Hardware Monitoring, Reliability & Benchmarking](MEMBER_3_GUIDE.md)
- [Member 4 Guide — Backend APIs, Frontend, Dashboard & Integration](MEMBER_4_GUIDE.md)
- [End-to-End Integration Flow](INTEGRATION_FLOW.md)
- [Git Workflow & Contribution Plan](CONTRIBUTION_PLAN.md)
