# Member 1 Guide: ZDT-HS Core, Model Lifecycle, Hot Swapping & Governance

**Primary Owner Scope:** `lifecycle/`, `governance/`, `assessment/` (services, evaluators, domain, repositories), `domain/`, `repository/`, `service/ModelHistoryService.java`.

---

## 1. Problem Your Module Solves

1. **Native JVM Crashes During Hot Swaps:** In `onnxruntime:1.19.2`, `OrtSession.closed` is a plain non-volatile `boolean` with no lock synchronizing `run()` and `close()`. Calling `OrtSession.close()` while another thread is inside `session.run()` frees the C++ native handle and causes `EXCEPTION_ACCESS_VIOLATION` crashes in 99–100% of trials (`CloseDuringRunHarness`).
2. **Unchecked Model Deployments:** Without governance, any unverified ONNX file could be swapped into production, or a single operator could self-approve a broken model without an audit trail.
3. **Audit Tampering & Drift:** Lifecycle, gate, and assessment decisions must be recorded in a deterministic, tamper-evident ledger.

---

## 2. Required Fundamentals

- **Java Concurrency:** `AtomicReference`, `AtomicInteger`, `AtomicBoolean`, compare-and-set (`compareAndSet`), `ScheduledExecutorService`, and `ExecutorService`.
- **ONNX Runtime Lifecycle:** `OrtEnvironment`, `OrtSession`, and `OrtSession.RunOptions.setTerminate(true)` for cooperative native cancellation.
- **Cryptography & Persistence:** SHA-256 hash chaining (`MessageDigest`), Spring Data JPA, and pessimistic database locking (`LockModeType.PESSIMISTIC_WRITE` via `AuditEventRepository.lockLatest()`).
- **Governance Patterns:** Dual-control (four-eyes / separation of duty) and state-machine transitions.

---

## 3. Architecture & Working

Your module implements two interlocking state machines:

1. **Runtime Lifecycle (`ModelVersion` & `NaiveVersionManager`):**
   - `ACTIVE` -> `DRAINING` -> `TERMINATING` -> `CLOSING` -> `CLOSED` (or `QUARANTINED` if `activeRequests > 0` past `drain-deadline-ms`).
   - A 500 ms `eviction-watchdog` thread sweeps all loaded versions with an adaptive deadline from `HardwareMonitoringService`.
2. **Governance & Assessment (`GovernanceService`, `AssessmentEngine`, `AuditWriter`):**
   - Models move through `REGISTERED -> VALIDATED -> APPROVED -> RETIRED` (or `VALIDATION_FAILED` / `REJECTED`).
   - `NaiveVersionManager.executeSwap()` enforces `GovernanceGate` (Gate 1), `AssessmentGate` (Gate 2), and `HardwareSafetyGate` (Gate 3, owned by M3) before atomically updating `currentVersionId`.
   - Every decision is appended to `audit_events` with `hash_n = SHA256(prevHash || seq || timestamp || eventType || versionId || actor || correlationId || payload)`.

---

## 4. Actual Code Walkthrough

- **`ModelVersion.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/lifecycle/ModelVersion.java`):
  - `acquire()`: Double-checked active guard—checks `state == ACTIVE`, increments `activeRequests`, re-checks `state == ACTIVE` (decrements and throws `IllegalStateException` on race), and returns a `Lease`.
  - `markForEviction()`: Atomically transitions `ACTIVE -> DRAINING -> TERMINATING`, records `terminatedAtMs`, calls `runOptions.setTerminate(true)`, and closes immediately if `activeRequests == 0`.
  - `checkDrainDeadline(long deadlineMs)`: Called by the watchdog; if elapsed `>= deadlineMs` and requests are still stuck, transitions to `QUARANTINED` and intentionally skips `session.close()` to prevent a native segfault.
- **`NaiveVersionManager.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/lifecycle/NaiveVersionManager.java`):
  - `executeSwap(String versionId, boolean isSelfHealing, String mode)`: Runs Gate 1, Gate 2, Gate 3, swaps `currentVersionId.getAndSet(versionId)`, logs to `ModelHistoryService` and `AuditWriter`, and calls `previous.markForEviction()`.
  - `evaluateThreeGates(String versionId)`: Aggregates `GovernanceGate.evaluate()`, `AssessmentGate.evaluate()`, and `HardwareSafetyGate.evaluate()`.
- **`GovernanceService.java` & `GovernanceGate.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/governance/`):
  - `register()` loads the model as standby, computes file SHA-256, and extracts ONNX input/output shapes.
  - `validate()` acquires a `ModelVersion.Lease`, verifies SHA-256, checks `session.getInputInfo()`, and runs a zero-tensor dry run.
  - `approve()` enforces dual control (`registeredBy != actor`).
- **`AssessmentEngine.java` & `AssessmentGate.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/assessment/service/`):
  - `AssessmentEngine.evaluate()` runs `COMPUTED` evaluators (`FileIntegrityEvaluator`, `ModelLoadsEvaluator`, `ShapeCheckEvaluator`, `LatencyP99Evaluator`) without overwriting `SUBMITTED` evidence, then computes `ComplianceScorer` and `RiskClassifier` (`LOW`/`MEDIUM`/`HIGH`/`CRITICAL`).
  - `AssessmentGate.evaluate()` blocks swaps if no assessment exists, `overallStatus == FAIL`, `complianceScore < 70.0`, or any `CRITICAL` metric is `NOT_ASSESSED`.
- **`AuditWriter.java` & `AuditVerifier.java`**:
  - `AuditWriter.append()` uses `synchronized` + `PROPAGATION_REQUIRES_NEW` + `repo.lockLatest()` so concurrent writers never fork the hash chain.
  - `AuditVerifier.verify()` replays from `seq = 1` against `GENESIS` (`"0".repeat(64)`).

---

## 5. Step-by-Step Execution Flow

1. Startup (`ZdtHsApplication`): `NaiveVersionManager.loadVersion()` loads configured models; `GovernanceService.bootstrapLoadedVersions()` auto-approves them and seeds baseline assessments.
2. Operator registers candidate `v3` (`GovernanceService.register()`), validates it (`validate()`), and a second actor approves it (`approve()`).
3. Operator starts and evaluates an assessment (`AssessmentService.start()` -> `AssessmentEngine.evaluate()`).
4. Operator triggers swap (`NaiveVersionManager.swapTo("v3")`):
   - `GovernanceGate.assertCanSwap("v3")` passes.
   - `AssessmentGate.assertCanSwap("v3")` passes.
   - `HardwareSafetyGate.assertCanSwap("v3", false)` passes.
   - `currentVersionId` flips atomically from `v2` to `v3`.
   - `v2.markForEviction()` fires `setTerminate(true)`; when `v2` leases drain to `0`, `transitionToClosed()` closes `OrtSession`, removes Micrometer gauges, and records close in `ModelHistoryService`.

---

## 6. Integration with Other Members

- **With Member 2 (`InferenceService`):** `InferenceService` acquires `ModelVersion.Lease` via `NaiveVersionManager.acquireCurrent()` or `acquireVersion(id)` and releases it in `finally`.
- **With Member 3 (`HardwareSafetyGate`, `HardwareMonitoringService`, `SelfHealingService`):** `NaiveVersionManager` calls `HardwareSafetyGate.assertCanSwap()` during swaps and `HardwareMonitoringService.getEffectiveDrainDeadlineMs()` in `sweep()`. `SelfHealingService` calls `NaiveVersionManager.swapToSelfHealing()`.
- **With Member 4 (`AdminController`, `GovernanceController`, `AssessmentController`):** Controllers expose your services over REST.

---

## 7. Practical Demonstration

1. Start the application (`cd ZDT-HS && ./mvnw spring-boot:run`).
2. Verify hash chain: `GET http://localhost:8081/governance/audit/verify` -> `{"ok": true, ...}`.
3. Register a model as `alice`, validate as `alice`, then attempt to approve as `alice` -> observe `409 Conflict` (two-person violation). Approve as `bob` -> succeeds.
4. Trigger a slow inference (`POST /infer/slow?sleepMs=8000`) and concurrently swap (`POST /admin/models/swap?versionId=v1`). Observe the slow request abort cleanly with HTTP `503` (`"retry_safe": true`) and zero JVM crashes.

---

## 8. Viva Questions & Answers

1. **Q: Why can't we just call `OrtSession.close()` after a timeout?**
   A: `OrtSession.closed` is non-volatile and unsynchronized with `run()`. Closing while `run()` executes in `onnxruntime.dll` causes `EXCEPTION_ACCESS_VIOLATION` in 99–100% of trials. Instead, we call `runOptions.setTerminate(true)` and quarantine if threads still don't exit by `drain-deadline-ms`.
2. **Q: How does `ModelVersion.acquire()` avoid a race with `markForEviction()`?**
   A: It uses a double-checked guard: check `state == ACTIVE`, increment `activeRequests`, re-check `state == ACTIVE`. If `state` changed in between, it decrements `activeRequests` and throws `IllegalStateException`.
3. **Q: Why does `AuditWriter.append()` use both `synchronized` and `PROPAGATION_REQUIRES_NEW`?**
   A: So that even when called inside an outer Spring transaction (or concurrently by `SelfHealingService`), each audit row computes `seq`/`prevHash` and commits inside the lock before the next writer reads `lockLatest()`.
4. **Q: What happens if a `SUBMITTED` metric and a `COMPUTED` evaluator exist for the same `metricId`?**
   A: `AssessmentEngine.evaluate()` enforces submitter precedence: if `existing.getProvenance() == EvidenceProvenance.SUBMITTED`, the automated evaluator is skipped.
5. **Q: How are Micrometer gauge leaks prevented across repeated swaps?**
   A: `ModelVersion.transitionToClosed()` explicitly calls `registry.remove(activeRequestsGauge)` and `registry.remove(retiringGauge)` before setting `CLOSED`.

---

## 9. Individual Coding Tasks & Testing Instructions

### Coding Tasks (Implement on `feat/m1-lifecycle-governance`)
1. **Graceful Drain-Before-Terminate Window (`ModelVersion.java`):**
   - Add a configurable `gracefulDrainWindowMs` (default `250 ms`) in `markForEviction()`: transition `ACTIVE -> DRAINING`, wait up to `gracefulDrainWindowMs` if `activeRequests.get() > 0` for fast in-flight requests to finish naturally, and only then transition `DRAINING -> TERMINATING` and call `runOptions.setTerminate(true)`.
2. **External Audit Checkpoint Export (`AuditVerifier.java`):**
   - Add `exportCheckpoint(Path outputPath)` that verifies the chain and appends `{seq, hash, timestamp, ok}` to a local checkpoint file so an external monitor can detect full-table DB rewrites.

### Testing Instructions
```bash
cd ZDT-HS
./mvnw test -Dtest="GovernanceIntegrationTests,AssessmentGateTests,AssessmentIntegrationTests,CheckpointEvaluatorTests,ComplianceScorerTests,RiskClassifierTests"
```
Add new unit tests covering `gracefulDrainWindowMs` (natural drain vs. forced terminate) and `AuditVerifier.exportCheckpoint()`.
