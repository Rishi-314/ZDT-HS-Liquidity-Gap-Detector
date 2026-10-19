# Finding 08 — Cost of Bounded Eviction (Sleep-Before-Run Workload)

**Date:** 2026-09-22
**Revised:** 2026-10-20 (safety claim corrected per T1)
**Stage:** 3 (Experiment B)
**Status:** Complete — validity conditional on workload

> **Correction notice (2026-10-20):** The original version of this
> finding claimed that timeout-based forced eviction "bounds eviction
> latency" with no safety caveat. T1 showed that force-closing an
> `OrtSession` while `run()` is executing crashes the JVM natively.
> This finding's measurements are valid **only** for the sleep-before-
> run workload used in Stage 3, where forced eviction never overlapped
> a live `run()`. See T1, T1b, and T1c for the corrected protocol.

## Purpose

Measure the client-visible cost of bounding eviction under a workload
with concurrent swaps and slow requests. **The "slow" endpoint sleeps
before calling `run()`.** This means forced eviction targets idle
sessions, not live inferences. Results here do not extrapolate to
workloads where `run()` itself is slow.

## Setup

- 8 workers, 10% of requests hit `/infer/slow?sleepMs=5000`
- Swap interval 2000 ms, duration 180 s
- 90 swaps, 2,857 requests
- MNIST-12 model (26 KB)

## Results

| Metric | Naive (Stage 2) | Full protocol (Stage 3) |
|---|---|---|
| Requests ok | 2,969 | 2,857 |
| Requests err (503) | **0** | **6** |
| Throughput | 16 req/s | 15.5 req/s |
| Swaps | 90 | 90 |
| Swap errors | 0 | 0 |
| Peak pin count | 5 | 8 (briefly) |
| WS delta | +10 MB | **+4.35 MB** |
| `forced.evict.count` | n/a | **3** |

## Interpretation

The timeout policy fires on idle sessions (because slow requests
sleep before calling `run()`). Result: 3 forced evictions, 5 client-
visible 503s, and bounded memory. This is the "cheap" path — no
native crash risk because no live `run()` is ever interrupted.

**The 0.17% error rate is real, but it measures the cost of
administrative cleanup, not the cost of interrupting live inference.**

## Workload caveat

If `/infer/slow` had invoked `run()` on a genuinely slow inference
(large batch, heavy model), forced eviction would have targeted a
live session. T1 shows this crashes the JVM 100% of the time at
close delays up to 28 ms.

The Stage 3 protocol as originally implemented was therefore unsafe
for real live-inference overlap. The redesign (T1b, T1c) fixes this
with `RunOptions.setTerminate` — and shifts the cost measurement to
a genuinely different regime. A follow-up experiment (Stage 3.5)
using real long inference would produce a new cost figure; this
finding's 0.17% should not be cited as "the cost of bounding
production hot-swap."

## What remains valid

- The fan-out cost model (client errors ≈ forced evictions ×
  average in-flight requests per version) is a sound model.
- The measurement methodology (forked trials, Wilson intervals,
  snapshot cadence) is sound.
- The number is a real number for its workload.

## What does not remain valid

- The claim that this validates Fix 3 as a safe mechanism for
  production hot-swap.
- The implication that 0.17% is what an operator should expect
  under any workload.

## Cross-references

- **T1** — hazard characterization: close-during-run crashes
- **T1b** — harness-level fix validation (terminate-then-close)
- **T1c** — application-level fix validation (state machine)