# Git Workflow & Team Contribution Plan

This plan defines branch isolation, commit conventions, testing gates, and reviewed integration into `main` so all four members can develop and demonstrate their improvements independently without merge conflicts.

---

## 1. Branching Strategy

`main` is protected and always kept buildable (`./mvnw test` must pass). Each member works on a dedicated feature branch branched from `main`:

| Member | Feature Branch | Primary Scope |
|---|---|---|
| **Member 1** | `feat/m1-lifecycle-governance` | `lifecycle/`, `governance/`, `assessment/` services & evaluators |
| **Member 2** | `feat/m2-liquidity-inference` | `liquidity/` engine/router/monitor, `inference/` service |
| **Member 3** | `feat/m3-hardware-benchmark` | `hardware/` monitoring/gate/self-healing, `observability/`, `benchmark/` |
| **Member 4** | `feat/m4-api-dashboard-ui` | `*Controller.java`, `DashboardController`, `GlobalExceptionHandler`, `static/` |

> [!IMPORTANT]
> **File-Lock Rule:** Members must only modify files listed under their ownership in [TEAM_OVERVIEW.md](TEAM_OVERVIEW.md). If a cross-member interface change is required (e.g., adding a field to a DTO returned by a service to a controller), agree on the signature first and land the provider commit before the consumer PR.

---

## 2. Recommended Commit Sequence per Member

### Member 1 (`feat/m1-lifecycle-governance`)
1. `feat(lifecycle): add configurable graceful drain window before setTerminate`
2. `feat(audit): add AuditVerifier checkpoint export for external hash anchoring`
3. `test(lifecycle): add unit tests for graceful drain and audit checkpoint verification`

### Member 2 (`feat/m2-liquidity-inference`)
1. `feat(liquidity): implement spectral flatness noiseLevel in SpectralRouter`
2. `feat(inference): add NaN/Inf and inverted-spread guards plus per-model threshold config`
3. `test(liquidity): add unit tests for SpectralRouter noise routing and tensor validation`

### Member 3 (`feat/m3-hardware-benchmark`)
1. `feat(hardware): add Linux sysfs/procfs thermal and RSS fallback probes`
2. `feat(self-healing): add oscillation flap guard with cooldown lock and audit event`
3. `test(hardware,benchmark): add flap-guard tests and benchmark regression assertions`

### Member 4 (`feat/m4-api-dashboard-ui`)
1. `feat(api): add Jakarta Bean Validation on request DTOs and 400 error handling`
2. `feat(ui): add exponential-backoff SSE reconnect and status badge in zdt-ui.js`
3. `test(web): add MockMvc controller tests for Admin, Dashboard, Liquidity, and Benchmark`

---

## 3. Reviewed Integration Workflow into `main`

1. **Sync with `main`:** Before opening a Pull Request, rebase onto the latest `main`:
   ```bash
   git fetch origin
   git rebase origin/main
   ```
2. **Run Local Verification:**
   ```bash
   cd ZDT-HS
   ./mvnw test
   ```
3. **Pull Request & Peer Review:**
   - Each PR must be reviewed by at least **one peer** whose subsystem interfaces with the change:
     - M1 PR reviewed by M3 (gates/watchdog) or M4 (admin/governance APIs).
     - M2 PR reviewed by M1 (lease usage) or M3 (thermal fallback).
     - M3 PR reviewed by M1 (hardware gate) or M2 (liquidity fallback).
     - M4 PR reviewed by M1/M2/M3 (API contract alignment).
4. **Merge Order (to minimize integration friction):**
   1. `feat/m1-lifecycle-governance` (core lifecycle & audit contracts)
   2. `feat/m2-liquidity-inference` (ML & inference contracts)
   3. `feat/m3-hardware-benchmark` (hardware & benchmark contracts)
   4. `feat/m4-api-dashboard-ui` (controllers & UI consuming updated services)
5. **Post-Merge Smoke Check:**
   - Run `./mvnw clean test` on `main`.
   - Start the app (`./mvnw spring-boot:run`) and verify `GET /actuator/health`, `GET /governance/audit/verify`, and `POST /api/liquidity/detect`.
