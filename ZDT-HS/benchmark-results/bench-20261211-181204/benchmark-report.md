# ZDT-HS Before vs After Benchmark Report (`bench-20261211-181204`)

- **Started:** 2026-12-11T18:12:04.367912700Z
- **Completed:** 2026-12-11T18:13:55.765950900Z
- **Config:** repetitions=5, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 2.951 ms (±0.392) | 1.299 ms (±0.144) | +56.0% better |
| P50 latency | 1.362 ms (±0.102) | 0.668 ms (±0.036) | +51.0% better |
| P95 latency | 8.568 ms (±1.492) | 5.204 ms (±0.498) | +39.3% better |
| P99 latency | 28.942 ms (±2.884) | 8.102 ms (±0.782) | +72.0% better |
| Max latency | 34.084 ms (±2.385) | 33.017 ms (±20.081) | +3.1% better |
| Model swap duration | 41.674 ms (±7.547) | 66.344 ms (±26.876) | -59.2% (higher overhead) |
| Peak RAM usage | 371.644 MB (±30.219) | 419.976 MB (±1.334) | -13.0% (higher overhead) |
| Memory overhead | 0.744 MB (±1.406) | 24.146 MB (±28.669) | -3145.4% (higher overhead) |
| CPU utilization | 35.104 % (±3.026) | 34.944 % (±2.627) | +0.5% better |
| CPU temperature | 92.636 °C (±0.477) | 90.930 °C (±1.796) | +1.8% better |
| Page-fault rate | 172329.898 /s (±20524.808) | 109801.580 /s (±34801.329) | +36.3% better |
| Throughput | 227.250 req/s (±10.297) | 245.070 req/s (±5.684) | +7.8% better |
| Failed requests | 7.600 count (±2.510) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 150.549 ms (±28.281) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 32.553 ms (±5.006) | 149.808 ms (±16.655) | -360.2% (higher overhead) |
