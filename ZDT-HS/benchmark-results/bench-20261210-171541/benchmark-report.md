# ZDT-HS Before vs After Benchmark Report (`bench-20261210-171541`)

- **Started:** 2026-12-10T17:15:41.833920500Z
- **Completed:** 2026-12-10T17:16:24.168977400Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 0.925 ms (±0.038) | 0.467 ms (±0.054) | +49.5% better |
| P50 latency | 0.656 ms (±0.045) | 0.391 ms (±0.036) | +40.4% better |
| P95 latency | 1.927 ms (±0.236) | 0.827 ms (±0.116) | +57.1% better |
| P99 latency | 9.320 ms (±0.932) | 1.919 ms (±0.315) | +79.4% better |
| Max latency | 34.112 ms (±18.946) | 24.736 ms (±10.812) | +27.5% better |
| Model swap duration | 13.958 ms (±1.900) | 27.922 ms (±3.535) | -100.0% (higher overhead) |
| Peak RAM usage | 389.443 MB (±0.289) | 410.097 MB (±3.016) | -5.3% (higher overhead) |
| Memory overhead | 8.050 MB (±10.517) | 11.173 MB (±12.728) | -38.8% (higher overhead) |
| CPU utilization | 66.443 % (±2.206) | 68.490 % (±2.162) | -3.1% (higher overhead) |
| CPU temperature | 87.687 °C (±4.059) | 89.677 °C (±0.555) | -2.3% (higher overhead) |
| Page-fault rate | 61913.633 /s (±24768.513) | 66656.580 /s (±6727.127) | -7.7% (higher overhead) |
| Throughput | 422.390 req/s (±29.643) | 486.760 req/s (±3.986) | +15.2% better |
| Failed requests | 1.333 count (±1.528) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 55.227 ms (±7.911) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 12.974 ms (±2.160) | 49.274 ms (±7.871) | -279.8% (higher overhead) |
