# ZDT-HS Before vs After Benchmark Report (`bench-20261210-165514`)

- **Started:** 2026-12-10T16:55:14.819590800Z
- **Completed:** 2026-12-10T16:55:52.293377900Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 0.825 ms (±0.107) | 0.399 ms (±0.029) | +51.6% better |
| P50 latency | 0.624 ms (±0.023) | 0.327 ms (±0.027) | +47.6% better |
| P95 latency | 1.305 ms (±0.073) | 0.737 ms (±0.071) | +43.5% better |
| P99 latency | 10.622 ms (±6.713) | 1.929 ms (±0.364) | +81.8% better |
| Max latency | 21.394 ms (±0.977) | 20.500 ms (±7.955) | +4.2% better |
| Model swap duration | 15.407 ms (±5.014) | 60.013 ms (±18.722) | -289.5% (higher overhead) |
| Peak RAM usage | 343.363 MB (±133.144) | 494.797 MB (±13.392) | -44.1% (higher overhead) |
| Memory overhead | 86.017 MB (±139.159) | 41.153 MB (±32.378) | +52.2% better |
| CPU utilization | 69.330 % (±2.781) | 67.150 % (±0.799) | +3.1% better |
| CPU temperature | 91.633 °C (±1.240) | 87.947 °C (±1.487) | +4.0% better |
| Page-fault rate | 77438.930 /s (±16942.971) | 86237.827 /s (±8371.368) | -11.4% (higher overhead) |
| Throughput | 430.220 req/s (±57.269) | 409.760 req/s (±40.443) | -4.8% (lower) |
| Failed requests | 2.667 count (±4.619) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 61.593 ms (±20.047) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 13.117 ms (±5.792) | 28.536 ms (±11.067) | -117.6% (higher overhead) |
