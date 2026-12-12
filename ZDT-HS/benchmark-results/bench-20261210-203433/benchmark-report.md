# ZDT-HS Before vs After Benchmark Report (`bench-20261210-203433`)

- **Started:** 2026-12-10T20:34:33.537501700Z
- **Completed:** 2026-12-10T20:35:51.997442300Z
- **Config:** repetitions=10, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 2.075 ms (±0.130) | 1.794 ms (±0.148) | +13.5% better |
| P50 latency | 1.051 ms (±0.030) | 1.031 ms (±0.018) | +1.9% better |
| P95 latency | 6.198 ms (±0.516) | 6.575 ms (±0.905) | -6.1% (higher overhead) |
| P99 latency | 21.742 ms (±4.450) | 10.461 ms (±1.508) | +51.9% better |
| Max latency | 31.607 ms (±2.449) | 20.424 ms (±5.086) | +35.4% better |
| Model swap duration | 26.165 ms (±1.649) | 56.292 ms (±12.087) | -115.1% (higher overhead) |
| Peak RAM usage | 385.388 MB (±2.295) | 452.884 MB (±41.387) | -17.5% (higher overhead) |
| Memory overhead | 5.455 MB (±7.351) | 15.863 MB (±24.444) | -190.8% (higher overhead) |
| CPU utilization | 39.374 % (±3.277) | 37.959 % (±2.407) | +3.6% better |
| CPU temperature | 69.117 °C (±1.828) | 69.291 °C (±0.747) | -0.3% (higher overhead) |
| Page-fault rate | 45389.423 /s (±17637.525) | 51090.068 /s (±16430.096) | -12.6% (higher overhead) |
| Throughput | 241.417 req/s (±3.503) | 237.901 req/s (±5.739) | -1.5% (lower) |
| Failed requests | 2.200 count (±1.989) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 97.510 ms (±6.402) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 22.552 ms (±4.380) | 127.080 ms (±10.584) | -463.5% (higher overhead) |
