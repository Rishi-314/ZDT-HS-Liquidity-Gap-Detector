# Presentation Talking Points (Revised 2026-10-20)

## Slide 1 — Introduction

- Hot-swapping: replace a model without restarting the service
- Reference: Acumos (AT&T, 2024) — `/model` endpoint, file-overwrite
- Our system: ZDT-HS — Spring Boot 4.0.8 + ONNX Runtime 1.19.2
- Two model scales: MNIST-12 (26 KB), ResNet-50 (~100 MB)
- Goal: measure what the Acumos paper leaves unmeasured — the
  behavior of the swap under load, at the native boundary

## Slide 2 — Motivation

- Acumos paper reports **no** latency, throughput, or memory numbers
- Source inspection shows **no** locking, no drain-wait, no rollback,
  no validation, permanent classloader additions
- The pattern is claimed, not characterized
- Our contribution: reproduce it, instrument it, break it, fix it

## Slide 3 — Findings 1–9 (lifecycle defects)

### Fast traffic baseline
- 662,024 requests, 0 errors, +11 MB growth
- **Concurrency alone is not the failure mode**

### Mixed load (10% slow requests + swaps)
- Naive: 0 errors, but 5 versions pinned simultaneously
- Fixed: 6 client 503s per 2,865 requests (0.21%), +4.35 MB growth

### Aggressive swaps
- Naive: 353 swaps, +112 MB growth, requires GC to recover
- Fixed: 344 swaps, +5.85 MB growth, no GC needed

### Scale-up (ResNet-50)
- Session footprint 5 KB → ~85 MB (17,000× amplification)
- Forced evictions 3–4/run → 22/run
- **All results conditional on the sleep-before-run workload**

## Slide 4 — T1: The hazard our mitigation was supposed to fix

**The critical experiment: closing a session during a live `run()`.**

Setup:
- Forked-JVM harness, 100 trials per delay, ResNet-50
- Worker calls `session.run()`; main thread calls `session.close()` after delayUs

Results (delay sweep, 1,400 trials):

| Delay (ms) | Failure rate | Wilson 95% |
|---|---|---|
| 0 | 99.0% | [94.6, 99.8] |
| 5 | 100% | [96.3, 100] |
| 20 | 100% | [96.3, 100] |
| 28 | 81.0% | [72.2, 87.5] |

**1 clean exception in 1,400 trials.** Failure is bimodal:
- `EXCEPTION_ACCESS_VIOLATION` in `onnxruntime.dll`
- `STATUS_STACK_BUFFER_OVERRUN` (8 instances)

Root cause (source inspection of ORT 1.19.2):
- `closed` is a plain non-volatile `boolean`
- `run()` does `if (!closed) { ... JNI ... }` — check-then-act, no atomicity
- `close()` frees native handle immediately, no lock, no drain wait
- No active-run counter, no CAS, no synchronized

**The documented mitigation: `RunOptions.setTerminate(true)`.**

## Slide 5 — T1b + T1c: The fix, validated

**T1b — Harness-level validation:**
- Trial mode @ 30 ms: 58% failure (58 overlapping trials, all crashed)
- Terminate-then-close @ 30 ms: **0% failure**
- Same machine, same harness, same model — only retirement sequence changed

**T1c — Application-level validation:**
- State machine in `ModelVersion`, `NaiveVersionManager`, `InferenceService`
- Test: fire 10-second slow inference, swap mid-flight
- Swap latency: 3.5 ms
- Slow request abort: 957 ms (not 10,000) with **HTTP 503**
- Eviction: +1 clean
- **Zero new `hs_err` files**

## Slide 6 — Conclusion

- The naive refcount design is correct under fast traffic
- The standard mitigation (forced eviction) crashes the JVM at the
  native boundary when close races `run()`
- The documented primitive (`setTerminate`) exists but is undocumented
  as the required coordination pattern
- The retirement state machine built around it eliminates the crash
  and produces clean failure semantics

**The Acumos pattern is structurally incomplete: no concurrency
semantics, no lifecycle bounds, no failure contract, and the
obvious mitigation crashes at the native boundary.**

## Slide 7 — Future steps

- Cross-platform validation (JDK 21, Linux, latest ORT release)
- Long-inference workload (batched ResNet-50) to validate cost
  model under real overlap
- Full 9-delay terminate sweep on clean machine
- Paper draft

## Q&A prep

**"Why didn't you find this in Stage 3?"**
> Our slow endpoint sleeps before calling `run()`. So forced eviction
> never overlapped a live `run()`. The test design structurally
> avoided the dangerous case. T1 was built specifically to test it.

**"Isn't this an ONNX Runtime bug?"**
> It's a documented-or-not question. The Javadoc is silent on
> close-during-run. The maintainers confirm it's unsupported
> (issue #21812) and that the correct pattern is `setTerminate`.
> So it's an application-layer hazard enabled by an undocumented
> contract. Our contribution is characterizing it and providing the
> correct application-layer protocol.

**"What's the strongest result?"**
> T1 — the 99–100% crash rate on overlap. That's a reproducible,
> quantified native hazard that no prior hot-swap paper has
> characterized. Everything else (fix, validation, cost model)
> builds on that.

**"Why is the terminate fix validated only at 2 delays?"**
> Because the mechanism is delay-independent by design. The closer
> fires terminate, `run()` returns, close runs. There's no window
> where close races a live run. Two delays (one inside the hazard
> window, one outside) are sufficient to demonstrate the mechanism
> holds at both extremes. A full sweep is a rigor item, not a
> novelty item.

**"What about tail latency? Do 503s cluster?"**
> Not measured in this iteration. The 503s come from force-eviction
> of pinned versions. Under real long-inference workloads, they
> would distribute with the arrival distribution of slow requests.
> Tail latency measurement is future work.