# ZDT-HS Before vs After Benchmark Report (`bench-20261210-165745`)

- **Started:** 2026-12-10T16:57:45.260110600Z
- **Completed:** 2026-12-10T16:58:23.660943800Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 1.047 ms (±0.088) | 0.480 ms (±0.052) | +54.2% better |
| P50 latency | 0.855 ms (±0.033) | 0.381 ms (±0.025) | +55.4% better |
| P95 latency | 1.898 ms (±0.305) | 0.823 ms (±0.192) | +56.6% better |
| P99 latency | 11.650 ms (±2.125) | 2.020 ms (±0.096) | +82.7% better |
| Max latency | 21.828 ms (±3.993) | 26.783 ms (±7.215) | -22.7% (higher overhead) |
| Model swap duration | 16.514 ms (±1.676) | 58.696 ms (±22.510) | -255.4% (higher overhead) |
| Peak RAM usage | 352.127 MB (±142.194) | 498.033 MB (±24.305) | -41.4% (higher overhead) |
| Memory overhead | 92.167 MB (±149.678) | 39.620 MB (±23.684) | +57.0% better |
| CPU utilization | 69.317 % (±1.664) | 67.957 % (±1.106) | +2.0% better |
| CPU temperature | 89.013 °C (±1.215) | 88.527 °C (±1.449) | +0.6% better |
| Page-fault rate | 74195.890 /s (±21267.142) | 80248.703 /s (±5939.451) | -8.2% (higher overhead) |
| Throughput | 462.727 req/s (±31.370) | 470.793 req/s (±6.507) | +1.7% better |
| Failed requests | 2.000 count (±2.646) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 63.971 ms (±6.662) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 14.366 ms (±2.768) | 27.591 ms (±3.138) | -92.1% (higher overhead) |
