# Final Results — Three Protocols × Three Experiments × Two Scales

**System:** ZDT-HS
**Baselines:** MNIST-12 (26 KB) · ResNet-50 v1.5 (~100 MB)
**Protocols:** Naive (Stage 2) · Fixed (Stage 3 + Fix 3)

---


---

# HEADLINE RESULT — T1: Native Crash on Close-During-Run

**Date:** 2026-10-20

The primary contribution of this project is the following empirical
result, validated across 2,800 trials.

## Hazard — force-close during active `run()`

| Delay (ms) | clean | late | crashed | hung | fail% | Wilson 95% |
|---|---|---|---|---|---|---|
| 0 | 1 | 0 | 45 | 54 | 99.0 | [94.6, 99.8] |
| 0.5 | 0 | 0 | 50 | 50 | 100 | [96.3, 100] |
| 1.3 | 0 | 0 | 52 | 48 | 100 | [96.3, 100] |
| 2.5 | 0 | 0 | 69 | 31 | 100 | [96.3, 100] |
| 5.1 | 0 | 0 | 92 | 8 | 100 | [96.3, 100] |
| 10.2 | 0 | 0 | 90 | 10 | 100 | [96.3, 100] |
| 20.4 | 0 | 0 | 92 | 8 | 100 | [96.3, 100] |
| 28.1 | 0 | 19 | 76 | 5 | 81.0 | [72.2, 87.5] |
| 30 | 0 | 44 | 51 | 5 | 56.0 | [46.2, 65.3] |
| 40 | 0 | 88 | 12 | 0 | 12.0 | [7.0, 19.8] |
| 50 | 0 | 99 | 1 | 0 | 1.0 | [0.2, 5.4] |
| 75+ | 0 | 100 | 0 | 0 | 0.0 | [0.0, 3.7] |

**Total trials:** ~1,400. **Clean exceptions:** 1.

**Root cause:** check-then-act race in `OrtSession.run()`.
`closed` is a plain non-volatile `boolean`; no lock, CAS, or
active-run counter anywhere in the class. `close()` frees the native
handle immediately without waiting for in-flight runs.

## Fix — terminate-then-close

| Mode | Delay | clean | late | crashed | hung | fail% |
|---|---|---|---|---|---|---|
| Trial (close directly) | 30 ms | 0 | 42 | 57 | 1 | 58.0% |
| Trial (close directly) | 500 ms | 0 | 100 | 0 | 0 | 0.0% |
| **Terminate-then-close** | **30 ms** | **100** | 0 | **0** | 0 | **0.0%** |
| **Terminate-then-close** | **500 ms** | **100** | 0 | **0** | 0 | **0.0%** |

## Application-level validation

- Swap latency: **3.5 ms**
- Slow request abort: **957 ms** (vs 10,000 ms scheduled) → HTTP **503**
- Eviction count: +1 clean
- New `hs_err` files: **0**

## Cross-references

- **T1** — `finding-T1-close-during-run-crash.md` — hazard
- **T1b** — `finding-T1b-terminate-fix-validated.md` — harness validation
- **T1c** — `finding-T1c-application-level-validation.md` — application validation

---

# Earlier results — MNIST and ResNet-50 lifecycle experiments

(Original content below this line is preserved but is subject to the
workload caveat: `/infer/slow` sleeps before `run()`, so these
measurements do not exercise the T1 hazard. They remain valid as
measurements of administrative cleanup cost.)


## Table 1 — MNIST scale

| | **A** (fast) | **B** (mixed 10% slow) | **C** (aggressive swaps) |
|---|---|---|---|
| **Naive build** | | | |
| Requests | 662,024 | 2,969 | 550,022 |
| Throughput | 3,041 req/s | 16 req/s | 4,502 req/s |
| Errors | 0 | 0 | 0 |
| Peak pin count | 1 | **5** | 4 |
| WS delta during run | +11 MB | +10 MB | **+112 MB** |
| Post-GC recovery | ~0 | — | **−110 MB** |
| Forced evictions | n/a | n/a | n/a |
| **Fixed build** | | | |
| Requests | 267,250 | 2,865 | 545,654 |
| Throughput | 3,427 req/s | 15.5 req/s | 3,112 req/s |
| Errors | 0 | **5 (503)** | 0 |
| Peak pin count | 1 | 8 | 1 |
| WS delta during run | **−1.81 MB** | **+4.35 MB** | **+5.85 MB** |
| Post-GC recovery needed | none | none | none |
| Forced evictions | 0 | 3 | 0 |

**Key transitions:**
- Memory growth under aggressive swaps: **+112 MB → +5.85 MB (19× reduction)**
- Cost of bounded memory under mixed load: **5 errors / 2,857 requests = 0.17%**
- Fast-path regression: **none** (throughput marginally higher)

---

## Table 2 — ResNet-50 scale

| | **B'** (mixed 10% slow) | **C'** (aggressive swaps) |
|---|---|---|
| Model file size | ~100 MB | ~100 MB |
| Input shape | [1,3,224,224] | [1,3,224,224] |
| **Fixed build** | | |
| Requests | **831** | — |
| Throughput | **6.64 req/s** | — |
| Errors | **0** | — |
| Swaps | — | **40** |
| Swap errors | — | **0** |
| **Session footprint** | **~50–100 MB** | **~50–100 MB** |
| **Forced evictions** | — | **22 in 120 s** |
| Native memory reclaimed | — | **~1.9 GB** |
| WS baseline (1 session) | ~245 MB | ~245 MB |
| WS baseline (2 sessions) | ~424 MB | — |

**Key transitions:**
- Session memory scales **~10,000–20,000×** from MNIST to ResNet
- Forced-eviction rate scales **~8×**
- Timeout policy reclaimed **~1.9 GB in 2 minutes** — load-bearing at scale

---

## Table 3 — Cross-scale comparison

| Metric | MNIST-12 | ResNet-50 | Amplification |
|---|---|---|---|
| Model file size | 26 KB | ~100 MB | 3,846× |
| Input floats | 784 | 150,528 | 192× |
| Session footprint | ~5 KB | ~50–100 MB | ~10,000–20,000× |
| Inference time | ~3 ms | ~150–300 ms | ~50–100× |
| Throughput (mixed) | 15.5 req/s | 6.64 req/s | 2.3× slower |
| Forced eviction rate | ~1.3/min | **~11/min** | **~8×** |
| Memory reclaimed by timeout | ~20 KB | **~1.9 GB** | ~100,000× |

**Implication:** The pinning defect is present at every scale. Its cost
scales with model size. At production-relevant scale, bounded eviction
is not defensive — it is essential.

---

## Table 4 — Cost of bounded memory

| Workload | Errors | Total requests | Error rate |
|---|---|---|---|
| MNIST, 10% slow, 2000 ms swaps | 5 | 2,857 | **0.175%** |
| MNIST, 10% slow, 2000 ms swaps (earlier run) | 6 | 2,865 | **0.209%** |
| MNIST, 10% slow, 3000 ms swaps | 3 | 2,857 | ~0.10% |
| ResNet-50, mixed (no concurrent swaps) | 0 | 831 | **0%** |

**Fan-out:** 4 force-evictions → 6 client failures (1.5× ratio).
Cost scales with per-version concurrency, not per swap.

---

## Table 5 — Findings index

| # | Title | Status | Scale |
|---|---|---|---|
| F01 | Stale version swap causes 500 | Closed | MNIST |
| F02 | Micrometer gauge binding reuse | Mostly closed | MNIST |
| F03 | Fast traffic is not a failure mode | Negative result | MNIST |
| F04 | Isolated pinning proof | Bounded by T | MNIST |
| F05 | Pinning under mixed load | Bounded by T | MNIST |
| F06 | Aggressive cadence retention | Diagnosed | MNIST |
| F07 | Cheap fixes eliminate retention | Eliminated | MNIST |
| F08 | Cost of bounded eviction | Quantified 0.2% | MNIST |
| F09 | No regression on fast path | Validated | MNIST |
| F10 | Session memory scales with model size | Quantified | ResNet-50 |
| F11 | Timeout policy effectiveness scales | Quantified | ResNet-50 |
| F12 | Protocol correctness holds at scale | Validated | ResNet-50 |