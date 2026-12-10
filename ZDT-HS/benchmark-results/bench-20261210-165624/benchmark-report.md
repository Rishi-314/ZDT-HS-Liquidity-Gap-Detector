# ZDT-HS Before vs After Benchmark Report (`bench-20261210-165624`)

- **Started:** 2026-12-10T16:56:24.629742700Z
- **Completed:** 2026-12-10T16:57:01.907558800Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 0.927 ms (±0.196) | 0.456 ms (±0.016) | +50.8% better |
| P50 latency | 0.649 ms (±0.120) | 0.365 ms (±0.035) | +43.8% better |
| P95 latency | 1.571 ms (±0.524) | 0.779 ms (±0.073) | +50.4% better |
| P99 latency | 9.387 ms (±5.688) | 1.811 ms (±0.215) | +80.7% better |
| Max latency | 30.048 ms (±7.452) | 48.696 ms (±36.582) | -62.1% (higher overhead) |
| Model swap duration | 16.858 ms (±5.981) | 47.135 ms (±8.409) | -179.6% (higher overhead) |
| Peak RAM usage | 380.167 MB (±162.249) | 518.860 MB (±26.697) | -36.5% (higher overhead) |
| Memory overhead | 104.423 MB (±167.558) | 39.933 MB (±34.610) | +61.8% better |
| CPU utilization | 69.940 % (±2.597) | 68.130 % (±1.230) | +2.6% better |
| CPU temperature | 89.947 °C (±1.460) | 88.713 °C (±0.769) | +1.4% better |
| Page-fault rate | 63973.250 /s (±15499.851) | 68787.470 /s (±5798.885) | -7.5% (higher overhead) |
| Throughput | 433.093 req/s (±45.623) | 463.360 req/s (±39.911) | +7.0% better |
| Failed requests | 3.667 count (±3.786) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 67.227 ms (±24.067) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 14.491 ms (±5.507) | 23.173 ms (±3.426) | -59.9% (higher overhead) |
