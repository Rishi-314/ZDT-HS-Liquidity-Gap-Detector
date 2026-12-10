# ZDT-HS Before vs After Benchmark Report (`bench-20261210-164119`)

- **Started:** 2026-12-10T16:41:19.290250400Z
- **Completed:** 2026-12-10T16:41:39.848786800Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 0.531 ms (±0.009) | 0.818 ms (±0.093) | -54.1% (higher overhead) |
| P50 latency | 0.230 ms (±0.022) | 0.421 ms (±0.037) | -83.0% (higher overhead) |
| P95 latency | 1.013 ms (±0.108) | 1.674 ms (±0.437) | -65.3% (higher overhead) |
| P99 latency | 5.757 ms (±0.361) | 12.672 ms (±2.064) | -120.1% (higher overhead) |
| Max latency | 45.349 ms (±5.207) | 59.750 ms (±10.320) | -31.8% (higher overhead) |
| Model swap duration | 16.962 ms (±0.230) | 85.540 ms (±3.053) | -404.3% (higher overhead) |
| Peak RAM usage | 549.067 MB (±54.202) | 551.467 MB (±1.946) | -0.4% (higher overhead) |
| Memory overhead | 127.207 MB (±219.160) | 23.053 MB (±37.049) | +81.9% better |
| CPU utilization | 77.877 % (±2.959) | 67.667 % (±4.562) | +13.1% better |
| CPU temperature | N/A | N/A | Unavailable (sensor offline) |
| Page-fault rate | 59992.033 /s (±18111.802) | 85842.477 /s (±22682.023) | -43.1% (higher overhead) |
| Throughput | 7452.970 req/s (±163.887) | 4906.300 req/s (±577.538) | -34.2% (lower) |
| Failed requests | 3.667 count (±0.577) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 58.435 ms (±5.078) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 14.114 ms (±2.961) | 46.107 ms (±12.250) | -226.7% (higher overhead) |
