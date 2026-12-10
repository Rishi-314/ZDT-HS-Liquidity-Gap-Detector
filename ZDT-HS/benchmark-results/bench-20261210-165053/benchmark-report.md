# ZDT-HS Before vs After Benchmark Report (`bench-20261210-165053`)

- **Started:** 2026-12-10T16:50:53.562464100Z
- **Completed:** 2026-12-10T16:51:30.549288800Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 1.053 ms (±0.194) | 0.390 ms (±0.005) | +63.0% better |
| P50 latency | 0.855 ms (±0.056) | 0.331 ms (±0.007) | +61.3% better |
| P95 latency | 1.925 ms (±0.543) | 0.709 ms (±0.019) | +63.2% better |
| P99 latency | 8.310 ms (±3.882) | 1.795 ms (±0.317) | +78.4% better |
| Max latency | 24.068 ms (±9.350) | 17.737 ms (±9.216) | +26.3% better |
| Model swap duration | 17.905 ms (±8.677) | 59.090 ms (±22.009) | -230.0% (higher overhead) |
| Peak RAM usage | 351.463 MB (±139.541) | 461.603 MB (±14.197) | -31.3% (higher overhead) |
| Memory overhead | 91.057 MB (±145.712) | 15.207 MB (±12.223) | +83.3% better |
| CPU utilization | 68.910 % (±2.082) | 68.273 % (±0.838) | +0.9% better |
| CPU temperature | 88.020 °C (±0.755) | 86.680 °C (±2.508) | +1.5% better |
| Page-fault rate | 67275.935 /s (±2164.051) | 75563.847 /s (±4823.634) | -12.3% (higher overhead) |
| Throughput | 458.033 req/s (±44.696) | 430.087 req/s (±25.363) | -6.1% (lower) |
| Failed requests | 3.000 count (±4.359) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 71.147 ms (±35.135) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 16.311 ms (±10.932) | 25.955 ms (±7.423) | -59.1% (higher overhead) |
