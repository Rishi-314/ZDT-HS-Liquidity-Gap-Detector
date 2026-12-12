# ZDT-HS Before vs After Benchmark Report (`bench-20261212-011858`)

- **Started:** 2026-12-12T01:18:58.238496Z
- **Completed:** 2026-12-12T01:19:32.898050600Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 2.796 ms (±0.248) | 2.937 ms (±0.487) | -5.0% (higher overhead) |
| P50 latency | 1.161 ms (±0.068) | 1.301 ms (±0.299) | -12.1% (higher overhead) |
| P95 latency | 8.237 ms (±0.920) | 9.665 ms (±1.203) | -17.3% (higher overhead) |
| P99 latency | 30.743 ms (±3.205) | 16.287 ms (±2.820) | +47.0% better |
| Max latency | 37.313 ms (±3.950) | 27.065 ms (±3.111) | +27.5% better |
| Model swap duration | 36.649 ms (±5.045) | 87.696 ms (±3.737) | -139.3% (higher overhead) |
| Peak RAM usage | 514.717 MB (±40.143) | 562.443 MB (±44.400) | -9.3% (higher overhead) |
| Memory overhead | 7.173 MB (±12.425) | 68.307 MB (±15.406) | -852.3% (higher overhead) |
| CPU utilization | 22.580 % (±13.547) | 30.143 % (±1.239) | -33.5% (higher overhead) |
| CPU temperature | N/A | N/A | Unavailable (sensor offline) |
| Page-fault rate | 90933.357 /s (±35834.589) | 73573.803 /s (±2279.250) | +19.1% better |
| Throughput | 225.797 req/s (±6.030) | 208.040 req/s (±14.013) | -7.9% (lower) |
| Failed requests | 7.667 count (±2.082) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 139.648 ms (±16.557) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 27.837 ms (±3.286) | 82.102 ms (±15.252) | -194.9% (higher overhead) |
