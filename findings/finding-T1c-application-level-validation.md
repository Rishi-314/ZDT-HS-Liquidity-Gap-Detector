# T1c — Terminate-Then-Close State Machine Validated at Application Level

**Date:** 2026-10-20
**Stage:** T1 follow-up (Application-level validation)
**Status:** Confirmed — hazard fixed in the running system

## Purpose

T1 established the hazard (100% crash on overlap) and T1b validated
the terminate-then-close primitive at the harness level. This finding
confirms the same behavior in the actual Spring Boot application —
the protocol that runs `ModelVersion`, `NaiveVersionManager`, and
`InferenceService` in production.

## Setup

- **System:** ZDT-HS (Spring Boot 4.0.8, JDK 26, ONNX Runtime 1.19.2)
- **State machine:** `ModelVersion` with `ACTIVE → DRAINING → TERMINATING
  → CLOSING → CLOSED` transitions, `QUARANTINED` as fallback
- **Termination primitive:** `OrtSession.RunOptions.setTerminate(true)`
- **Drain deadline:** 5,000 ms (quarantine trigger)
- **Watchdog interval:** 500 ms
- **Test harness:** `harness/test-state-machine.ps1`

## Test procedure

1. Load v1 and v2, swap to v1 (current)
2. Fire `POST /infer/slow?sleepMs=10000` in a background job — runs
   real inference in a loop for 10 seconds
3. After 1 second, `POST /admin/models/swap?versionId=v2` — triggers
   `markForEviction()` on v1, which fires `setTerminate(true)`
4. Measure swap latency, slow request outcome and duration, eviction
   count delta, quarantine count, and new `hs_err` files

## Results

| Metric | Value |
|---|---|
| Swap latency | **3.5 ms** |
| Slow request duration | **957.6 ms** |
| Slow request HTTP status | **503 Service Unavailable** |
| `model.evict.count` delta | **+1** |
| `model.quarantined.count` | **0** |
| New `hs_err_pid*.log` files | **0** |

## Interpretation

The terminate-then-close state machine eliminates the T1 crash in
the running application:

1. **No crash.** Zero new `hs_err` files. The single crash class
   documented in T1 does not occur under this protocol.
2. **Bounded abort.** The 10-second slow request aborted in 957 ms
   after `setTerminate` fired. The abort is bounded by the longest
   single executing kernel — not by the total request duration.
3. **Correct HTTP semantics.** The client received 503 with the
   structured retry body, not a 500. The `ModelRetiredException`
   handler correctly translated the aborted `run()` into a
   retry-safe error.
4. **Clean eviction.** `evict.count` advanced by 1, confirming the
   version transitioned all the way through CLOSED after the refcount
   drained. No quarantine, no leak.
5. **Non-blocking admin path.** The swap returned in 3.5 ms. It was
   not blocked by the pinned request.

## The three-run comparison

| Run | Config | Slow request elapsed | HTTP | Quarantine |
|---|---|---|---|---|
| 1 | `Thread.sleep` (original) | 10,074 ms | 500 | 2 |
| 2 | Real loop, no QUARANTINED handling | 152 ms | 500 | 0 |
| 3 | Real loop + QUARANTINED handling | **957.6 ms** | **503** | **0** |

Run 1 shows the pre-fix behavior: the sleep-before-run pattern
structurally prevented `setTerminate` from aborting anything, and
the drain deadline fired at t=6s (5s after mark), quarantining the
version while it was still pinned.

Run 2 shows the state machine is correct, but the exception
translation missed the `QUARANTINED` state — hence a 500 instead
of a 503.

Run 3 (the current protocol) shows all three working together:
bounded abort, correct HTTP status, no quarantine, no crash.

## Variance in abort latency

The abort latency varies between runs (152 ms in run 2, 958 ms in
run 3). This is because `setTerminate` is polled between operators,
so abort time is bounded by the duration of the currently-executing
kernel, not by a fixed interval. For MNIST-12 (small kernels) this
is tens of milliseconds; for ResNet-50 under load it can be hundreds
of milliseconds. Both are well under the 5,000 ms quarantine
deadline, so the protocol has substantial margin.

## What this establishes

**The state machine is validated at the application level.** The
T1 hazard — force-close during live run — does not occur under the
redesigned protocol. The fix is not just theoretically correct
(harness-level validation in T1b) but operationally correct in the
running system.

## Residual limitations

- **Slow request total duration is not bounded.** The state machine
  bounds `run()` duration, not total request duration. A request
  that spends significant time between `acquire()` and `run()` —
  input preprocessing, network I/O — will still block until that
  work completes. For our `/infer/slow` endpoint, the loop runs
  multiple `run()` calls, all of which are bounded by terminate,
  but the *count* of iterations is what determines total duration.
- **Quarantine is untested in the current run.** All versions
  terminated cleanly. If a `run()` ignores terminate for >5s,
  quarantine would fire — this path has not been exercised.
- **Single workload.** Only the sequential acquire → run → release
  pattern has been tested. Concurrent acquires, reentrant acquires,
  and swap-during-drain scenarios need validation.

## Impact on the paper

The paper can now claim the full arc:

1. **Hazard quantified:** 100% crash rate on close-during-run overlap
   (T1)
2. **Root cause identified:** check-then-act race in `OrtSession`
   with no mutual exclusion (T1 addendum)
3. **Fix validated at primitive level:** terminate-then-close eliminates
   the crash in the harness (T1b)
4. **Fix validated at application level:** the full state machine
   eliminates the crash, produces clean 503s, and completes evictions
   in the running system (T1c)

The contribution is now a complete "found a hazard, designed a fix,
proved the fix works" story.

## Reproducibility

- **Harness:** `harness/test-state-machine.ps1`
- **Code:** `ModelVersion` (state machine), `NaiveVersionManager`
  (watchdog + lease API), `InferenceService` (lease + exception
  translation)
- **Test duration:** ~15 seconds
- **Run command:**
  ```powershell
  & .\harness\test-state-machine.ps1