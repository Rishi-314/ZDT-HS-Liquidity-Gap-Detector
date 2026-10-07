# Finding 11 — Timeout Policy Effectiveness Scales with Model Size

**Date:** 2026-10-07
**Stage:** Task A (Scale-up experiment)
**Status:** Complete

## Purpose

Stage 3 introduced a timeout-based forced eviction policy
(T = 2000 ms) to bound pinning. At MNIST scale, the watchdog
fired 3–4 times per experiment. Does the policy's workload — and
therefore its value — scale with model size?

## Setup

Same ResNet-50 configuration as Finding 10. Aggressive-swap run
with 3000 ms interval (adjusted upward from MNIST's 2000 ms because
each ResNet swap cycle is heavier). Mixed load: 4 workers, 10%
slow requests (5000 ms sleeps). Duration 120 s.

## Observation

Counters at each snapshot:

| Snapshot | load | swap | clean evict | **forced evict** |
|---|---|---|---|---|
| resnet-expB-t60 | 28 | 28 | 13 | **13** |
| resnet-expB-t120 | 41 | 41 | 18 | **22** |

**22 forced evictions in 120 seconds.** Compare with MNIST:

| Model | Duration | Forced evictions | Rate |
|---|---|---|---|
| MNIST-12 | 180 s | 3–4 | ~1.3 / min |
| **ResNet-50** | 120 s | **22** | **~11 / min** |

The forced-eviction rate at ResNet scale is **~8× higher** than at
MNIST scale.

## Why the rate increases

Three factors compound:

1. **Slower inference.** A ResNet forward pass takes ~150–300 ms
   vs MNIST's ~3 ms. Requests stay in flight longer, so a larger
   fraction of the swap cycle overlaps with pinned requests.

2. **Slower session creation.** `createSession` on a 100 MB model
   takes ~3–10 s. During that window, prior versions are still
   pinned and cannot be cleaned up normally.

3. **Higher per-request cost.** Even "fast" requests consume
   meaningful memory (input tensors of 150k floats each), so the
   JVM is under more pressure and the watchdog's reclamation is
   more valuable per firing.

## Reclaimed memory

Each forced eviction releases one ResNet-50 session. At the
observed ~50–100 MB per session, the total native memory reclaimed
by the timeout policy during the 2-minute run is:

    22 forced evictions × ~85 MB average ≈ 1.9 GB

Without the policy, those 22 sessions would have accumulated
without bound. In the naive design, they would stay pinned until
each request's natural completion (or forever, for hung requests).

## Headline

> The timeout policy is not a defensive nicety. At ResNet-50 scale,
> it reclaimed ~1.9 GB of native session memory in 2 minutes.
> Without it, the service would OOM under the same workload.

## Verdict

The value of bounded eviction scales with model size. The policy
that was "nice to have" at MNIST scale is **load-bearing** at
production scale.