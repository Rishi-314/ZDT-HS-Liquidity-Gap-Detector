# ZDT-HS Before vs After Benchmark Report (`bench-20261210-165849`)

- **Started:** 2026-12-10T16:58:49.572516800Z
- **Completed:** 2026-12-10T16:59:27.505121200Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 0.966 ms (±0.059) | 0.532 ms (±0.057) | +44.9% better |
| P50 latency | 0.844 ms (±0.027) | 0.421 ms (±0.020) | +50.1% better |
| P95 latency | 1.650 ms (±0.236) | 1.028 ms (±0.208) | +37.7% better |
| P99 latency | 7.096 ms (±3.370) | 2.414 ms (±0.387) | +66.0% better |
| Max latency | 22.647 ms (±6.363) | 16.778 ms (±9.349) | +25.9% better |
| Model swap duration | 14.297 ms (±2.633) | 56.085 ms (±24.698) | -292.3% (higher overhead) |
| Peak RAM usage | 487.063 MB (±39.283) | 556.083 MB (±15.521) | -14.2% (higher overhead) |
| Memory overhead | 121.610 MB (±182.806) | 62.033 MB (±39.799) | +49.0% better |
| CPU utilization | 71.380 % (±0.430) | 66.460 % (±1.208) | +6.9% better |
| CPU temperature | 91.663 °C (±0.853) | 88.180 °C (±1.448) | +3.8% better |
| Page-fault rate | 74034.280 /s (±8337.799) | 75912.000 /s (±12749.422) | -2.5% (higher overhead) |
| Throughput | 477.627 req/s (±18.626) | 449.647 req/s (±19.709) | -5.9% (lower) |
| Failed requests | 0.333 count (±0.577) | 85.667 count (±31.214) | -25625.8% (higher overhead) |
| Inference downtime | 56.776 ms (±10.601) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 13.929 ms (±3.774) | 26.954 ms (±4.522) | -93.5% (higher overhead) |
