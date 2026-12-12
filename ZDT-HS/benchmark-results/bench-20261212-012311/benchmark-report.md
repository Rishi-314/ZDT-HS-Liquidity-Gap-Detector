# ZDT-HS Before vs After Benchmark Report (`bench-20261212-012311`)

- **Started:** 2026-12-12T01:23:11.388251100Z
- **Completed:** 2026-12-12T01:23:32.374554100Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 3.103 ms (±0.204) | 2.889 ms (±0.217) | +6.9% better |
| P50 latency | 1.283 ms (±0.076) | 1.287 ms (±0.019) | -0.3% (higher overhead) |
| P95 latency | 9.046 ms (±1.069) | 8.891 ms (±1.001) | +1.7% better |
| P99 latency | 28.523 ms (±1.190) | 14.764 ms (±0.587) | +48.2% better |
| Max latency | 35.876 ms (±4.852) | 42.698 ms (±27.132) | -19.0% (higher overhead) |
| Model swap duration | 35.735 ms (±5.483) | 28.908 ms (±3.738) | +19.1% better |
| Peak RAM usage | 489.117 MB (±114.941) | 482.233 MB (±24.925) | +1.4% better |
| Memory overhead | 4.847 MB (±4.428) | 33.170 MB (±14.327) | -584.3% (higher overhead) |
| CPU utilization | 30.857 % (±0.337) | 30.400 % (±1.911) | +1.5% better |
| CPU temperature | N/A | N/A | Unavailable (sensor offline) |
| Page-fault rate | 59859.930 /s (±16239.512) | 69917.063 /s (±16510.517) | -16.8% (higher overhead) |
| Throughput | 217.567 req/s (±1.939) | 210.250 req/s (±9.935) | -3.4% (lower) |
| Failed requests | 7.333 count (±0.577) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 129.209 ms (±15.040) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 26.476 ms (±3.466) | 58.905 ms (±1.128) | -122.5% (higher overhead) |
