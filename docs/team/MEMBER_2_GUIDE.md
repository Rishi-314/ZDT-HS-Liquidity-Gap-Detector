# Member 2 Guide: Liquidity Gap Detector, ML Models, ONNX Inference & Prediction

**Primary Owner Scope:** `liquidity/` (except `LiquidityController`), `inference/` (except `InferenceController`), `resources/models/*.onnx`, `resources/data/sample_data.csv`.

---

## 1. Problem Your Module Solves

1. **Orderbook Liquidity Gap Prediction:** Financial orderbooks experience sudden spread spikes and depth collapses ("liquidity gaps"). A single static ML model underperforms across different market regimes (calm, trending, noisy, or chaotic).
2. **Safe Native ONNX Execution:** Running PyTorch-exported ONNX models in Java (`OrtSession.run()`) requires exact `[1, 15, 10]` float tensor construction, thread-safe lease pinning against Member 1's lifecycle manager, and clean `503` retryable error translation if a model retires mid-flight.

---

## 2. Required Fundamentals

- **Microstructure Features:** Bid/ask spread, mid-price, top-of-book depth, rolling z-scores (`spreadZ`, `depthZ`), returns, rolling volatility, and momentum.
- **Signal Processing:** Discrete Fourier Transform (DFT) with Hanning windowing to separate low-frequency trend power from high-frequency noise.
- **ONNX Runtime Java API:** `OnnxTensor.createTensor(env, FloatBuffer, shape)`, `OrtSession.run()`, `OrtSession.Result`, and softmax probability extraction.
- **Resilient Serving:** Cooperative cancellation handling (`OrtException` -> `ModelRetiredException`) and thermal INT8 fallback routing.

---

## 3. Architecture & Working

Your module forms the **ML & Data Plane**:
1. **Feature Extraction (`LiquidityFeatureEngine`):** Maintains a rolling buffer (max 1,000 ticks) from `data/sample_data.csv`, custom ticks, or synthetic stress scenarios (`SPREAD_SPIKE`, `DEPTH_COLLAPSE`, `VOLATILE_TREND`, `CHAOTIC_SHOCK`), outputting `[1, 15, 10]` sequences.
2. **Regime Routing (`SpectralRouter`):** Computes returns over recent mid-prices, applies a Hanning window + DFT, and routes to one of four models:
   - `NORMAL` -> `tcn` (`liquidity-tcn.onnx`)
   - `TRENDING_VOLATILE` (`vol > 0.005 && trend > 0.3`) -> `lstm` (`liquidity-lstm.onnx`)
   - `NOISY` (`noise > 0.4 || highFreqRatio > 0.55`) -> `hybrid` (`liquidity-hybrid.onnx`)
   - `CHAOTIC` (`vol > 0.008` or `|spreadZ| > 3.0` or `|depthZ| > 3.0`) -> `rnn` (`liquidity-rnn.onnx`)
3. **Inference & Monitoring (`InferenceService`, `LiquidityMonitorService`):** Executes `OrtSession.run()` under a `ModelVersion.Lease`, fuses AI probability (`softmaxClass1(logits) > 0.9976`) with a rule-based guard (`spreadZ > 3.5 && depthZ < -2.5`), persists `LiquidityDetectionEntity`, and detects drift/disagreement via `ModelChangeEventEntity`.

---

## 4. Actual Code Walkthrough

- **`LiquidityFeatureEngine.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityFeatureEngine.java`):
  - `ingestSample()`, `ingestCustom()`, `ingestScenario()`: Ingests a tick and computes `ComputedFeatures` (10-element vector: `spread`, `spreadZ`, `bidDepthTop5`, `depthZ`, `midReturn`, `midPriceVolatility20`, `spreadVolatility20`, `midPriceMomentum5`, `depthMomentum10`, `depthVsSpreadRatio`).
  - `prepareSequence()`: Pads or slices the last `SEQUENCE_LENGTH` (15) vectors into a flat `float[150]` array for shape `[1, 15, 10]`.
  - `createIsolatedInstance()`: Allows `BenchmarkService` (Member 3) to run benchmarks without mutating the live singleton's rolling buffer.
- **`SpectralRouter.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/SpectralRouter.java`):
  - `analyze(List<Double> prices)`: Computes log/simple returns, applies Hanning window $w_i = 0.5(1 - \cos(2\pi i / (n-1)))$, runs DFT for $k = 0 \dots n/2 - 1$, and aggregates `trendStrength` ($\text{freq} < 0.1$) and `highFreqRatio` ($\text{freq} > 0.35$).
  - `route(recentPrices, spreadZ, depthZ)`: Returns `RoutingDecision(selectedModel, marketRegime, spectral)`.
- **`InferenceService.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/inference/InferenceService.java`):
  - `infer(data, shape, sleepMs)` & `inferVersion(versionId, data, shape)`: Delegates to `inferWithLease()`.
  - `inferWithLease()`: Loops `session.run(inputs, outputNames, opts)` when `sleepMs > 0` so `setTerminate(true)` interrupts real native execution. Catches `OrtException` / `IllegalStateException` on non-`ACTIVE` versions and throws `ModelRetiredException`. Always calls `lease.release()` in `finally`.
- **`LiquidityMonitorService.java`** (`ZDT-HS/src/main/java/com/EDI/ZDT_HS/liquidity/LiquidityMonitorService.java`):
  - `detect()`: Full pipeline—ingest -> `spectralRouter.route()` -> `prepareSequence()` -> thermal fallback check -> `inferenceService.inferVersion()` -> softmax + rule fusion -> `detectionRepo.save()` -> `notifyStateChanged()`.
  - `compareAll()`: Runs all 4 models (`rnn`, `lstm`, `hybrid`, `tcn`) on the same `[1, 15, 10]` tensor and logs `MODEL_DISAGREEMENT` if decisions diverge or probability spread `>= 0.35`.
  - `setThermalFallback(boolean active, String fallbackVersionId, String reason)`: Called by Member 3's `SelfHealingService` to redirect inference to `liquidity-tcn-int8`.

---

## 5. Step-by-Step Execution Flow

1. Client triggers `POST /api/liquidity/detect` (e.g., `{"scenario": "CHAOTIC_SHOCK"}`).
2. `LiquidityFeatureEngine` updates rolling price/spread/depth buffers and emits `[1, 15, 10]` float tensor.
3. `SpectralRouter` classifies the regime and selects `rnn` (unless `routingMode == "PINNED"` or `thermalFallbackActive == true`).
4. `LiquidityMonitorService` calls `InferenceService.inferVersion("liquidity-rnn", seqTensor, {1, 15, 10})`.
5. `InferenceService` acquires a `ModelVersion.Lease` from `NaiveVersionManager`, creates `OnnxTensor`, runs `session.run()`, and releases the lease.
6. `LiquidityMonitorService` computes `softmaxClass1(logits)`, evaluates `aiGap || ruleGap`, saves `LiquidityDetectionEntity`, checks behavioral drift, and broadcasts an SSE state update.

---

## 6. Integration with Other Members

- **With Member 1 (`NaiveVersionManager`, `GovernanceService`):** `InferenceService` pins `ModelVersion.Lease` during every inference call. `LiquidityMonitorService.hotSwapModel()` registers/validates/approves/assesses/swaps new ONNX files through Member 1's pipeline.
- **With Member 3 (`SelfHealingService`, `BenchmarkService`):** `SelfHealingService` toggles `liquidityService.setThermalFallback(true, "liquidity-tcn-int8", ...)` under thermal load. `BenchmarkService` uses `LiquidityFeatureEngine.createIsolatedInstance()` and `InferenceService.inferVersion()`.
- **With Member 4 (`LiquidityController`, `InferenceController`):** Controllers expose `/api/liquidity/*` and `/infer*`.

---

## 7. Practical Demonstration

1. Run normal detection: `POST http://localhost:8081/api/liquidity/detect` with `{"sequential": true}` -> observe `tcn` selected and `"NO GAP"`.
2. Inject shock: `POST http://localhost:8081/api/liquidity/detect` with `{"scenario": "CHAOTIC_SHOCK"}` -> observe `spreadZ > 3.0`, router switching to `rnn`, and `"GAP"` detected.
3. Compare ensemble: `GET http://localhost:8081/api/liquidity/compare` -> inspect side-by-side probabilities and latencies across `rnn`, `lstm`, `hybrid`, and `tcn`.

---

## 8. Viva Questions & Answers

1. **Q: Why does `LiquidityMonitorService` combine AI probability with a rule-based check (`spreadZ > 3.5 && depthZ < -2.5`)?**
   A: Hybrid AI + rule fusion guarantees extreme orderbook anomalies trigger `GAP` (`VERY_HIGH` confidence when both agree) even if a model is under-calibrated or running in INT8 fallback mode.
2. **Q: Why does `BenchmarkService` use `LiquidityFeatureEngine.createIsolatedInstance()`?**
   A: So synthetic benchmark traffic does not corrupt the live `LiquidityMonitorService` rolling price/spread/depth buffers or distort production drift baselines.
3. **Q: What does `InferenceService` do when `OrtSession.run()` throws `OrtException` during a hot swap?**
   A: It checks `version.getState()`. If the version is `DRAINING`, `TERMINATING`, `QUARANTINED`, `CLOSING`, or `CLOSED`, it throws `ModelRetiredException`, which maps to HTTP `503` with `Retry-After: 0` and `"retry_safe": true`.
4. **Q: Why does `SpectralRouter` apply a Hanning window before computing the DFT?**
   A: Windowing tapers the signal edges to zero, reducing spectral leakage when estimating low-frequency trend power vs. high-frequency noise power on finite price windows.

---

## 9. Individual Coding Tasks & Testing Instructions

### Coding Tasks (Implement on `feat/m2-liquidity-inference`)
1. **Spectral Flatness `noiseLevel` in `SpectralRouter.java`:**
   - Currently `SpectralRouter.analyze()` hardcodes `noiseLevel = 0.0` (line 79). Compute spectral flatness (geometric mean of power spectrum divided by arithmetic mean, normalized to `[0, 1]`) so `noise > 0.4` in `route()` actively identifies `NOISY` regimes and routes to `hybrid`.
2. **Input Sanitization & Per-Model Thresholds (`LiquidityFeatureEngine.java` & `InferenceService.java`):**
   - Reject `NaN`/`Infinity` values and inverted quotes (`bidPrice > askPrice`) in `LiquidityFeatureEngine.ingestCustom()` and `InferenceService.inferWithLease()` with `IllegalArgumentException` before creating `OnnxTensor`.

### Testing Instructions
```bash
cd ZDT-HS
./mvnw test -Dtest="LiquidityIntegrationTests"
```
Add unit tests for `SpectralRouter.analyze()`/`route()` (verifying `NOISY` regime triggers `hybrid`) and `LiquidityFeatureEngine.ingestCustom()` (verifying `NaN` / inverted-spread rejection).
