# ZDT-HS Before vs After Benchmark Report (`bench-20261210-170155`)

- **Started:** 2026-12-10T17:01:55.830289200Z
- **Completed:** 2026-12-10T17:02:34.775510Z
- **Config:** repetitions=3, durationMs=3000, concurrency=4, swapsPerRep=4, clientTimeoutMs=20

| Metric | Before ZDT-HS | After ZDT-HS | Improvement |
|---|---|---|---|
| Average inference latency | 1.080 ms (±0.398) | 0.390 ms (±0.012) | +63.9% better |
| P50 latency | 0.709 ms (±0.096) | 0.315 ms (±0.010) | +55.6% better |
| P95 latency | 2.381 ms (±1.509) | 0.720 ms (±0.042) | +69.8% better |
| P99 latency | 11.883 ms (±7.618) | 1.988 ms (±0.296) | +83.3% better |
| Max latency | 21.982 ms (±2.907) | 16.157 ms (±8.540) | +26.5% better |
| Model swap duration | 17.404 ms (±3.063) | 52.544 ms (±3.347) | -201.9% (higher overhead) |
| Peak RAM usage | 367.357 MB (±150.839) | 495.060 MB (±10.103) | -34.8% (higher overhead) |
| Memory overhead | 94.277 MB (±156.807) | 21.713 MB (±13.110) | +77.0% better |
| CPU utilization | 59.810 % (±7.068) | 65.643 % (±3.569) | -9.8% (higher overhead) |
| CPU temperature | 91.777 °C (±0.916) | 88.270 °C (±1.178) | +3.8% better |
| Page-fault rate | 78160.235 /s (±8174.190) | 77585.763 /s (±2829.038) | +0.7% better |
| Throughput | 389.333 req/s (±64.180) | 441.927 req/s (±25.376) | +13.5% better |
| Failed requests | 2.667 count (±3.786) | 0.000 count (±0.000) | +100.0% better |
| Inference downtime | 67.793 ms (±14.209) | 0.000 ms (±0.000) | +100.0% better |
| Model loading time | 15.415 ms (±5.724) | 31.108 ms (±4.837) | -101.8% (higher overhead) |
