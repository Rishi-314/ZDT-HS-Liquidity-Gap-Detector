---

## CORRECTION (2026-10-20) — Fix 3 Safety Status Downgraded

**Trigger:** T1 finding (native crash on close-during-run)

The Stage 3 summary above describes Fix 3 (timeout-based forced
eviction) as "closed" and validated. **This is incorrect under
real workloads.**

### What Stage 3 measured

Stage 3 experiments A, B, and C used a `/infer/slow` endpoint that
calls `Thread.sleep()` **before** invoking `run()`. As a result,
forced eviction only ever targeted idle sessions. The measured
0.17% client error rate reflects administrative cleanup, not the
cost of interrupting live inference.

### What T1 revealed

When forced eviction closes an `OrtSession` while `run()` is
executing on another thread, the JVM crashes natively. The failure
rate is **99–100% inside a ~28 ms window** (confirmed across 1,400
trials), with `EXCEPTION_ACCESS_VIOLATION` and
`STATUS_STACK_BUFFER_OVERRUN` in `onnxruntime.dll`.

The single clean exception observed (1/1400) is consistent with a
narrow check-then-act race in `OrtSession.run()`. Source inspection
of ORT 1.19.2 confirms: `closed` is a plain non-volatile boolean,
there is no lock, CAS, or active-run counter, and `close()` frees
the native handle immediately without waiting for in-flight runs.

### Corrected defect status

| Defect | Original status | Corrected status |
|---|---|---|
| F01 (stale map swap) | Closed | Closed |
| F02 (gauge binding reuse) | Mostly closed | Mostly closed |
| F04/F05 (unbounded pinning) | Closed by Fix 3 | **Fix 3 unsafe; redesigned** |
| F06 (JVM retention) | Closed by Fixes 1+2 | Closed |

### What replaces Fix 3

**T1b** validated the terminate-then-close primitive at the harness
level: `setTerminate(true)` fires a cooperative cancel, `run()`
returns with a termination error, and `session.close()` runs safely
after refcount drains.

**T1c** validated the full state machine at the application level:
swap latency 3.5 ms, slow request aborts in 957 ms with HTTP 503,
eviction clean, zero crashes.

### Updated Stage 3 status

Stage 3's map cleanup (Fix 1) and gauge deregistration (Fix 2)
remain valid. Fix 3 is superseded by the retirement state machine
(T1b, T1c), which is the current protocol in `ModelVersion`,
`NaiveVersionManager`, and `InferenceService`.

Stage 3's cost measurements (0.17% error rate, +4.35 MB growth)
are valid for the sleep-before-run workload only. They are not
the cost of bounding production hot-swap under real inference.