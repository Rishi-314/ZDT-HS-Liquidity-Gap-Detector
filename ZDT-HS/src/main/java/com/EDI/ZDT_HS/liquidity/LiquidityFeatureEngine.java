package com.EDI.ZDT_HS.liquidity;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Extracts orderbook features and constructs [1, 15, 10] sequences
 * matching Liquidity Gap Detector's feature pipeline.
 */
@Component
public class LiquidityFeatureEngine {

    private static final Logger log = LoggerFactory.getLogger(LiquidityFeatureEngine.class);
    public static final int SEQUENCE_LENGTH = 15;
    public static final int NUM_FEATURES = 10;
    private static final int MAX_BUFFER = 1000;
    private static final double[] DEFAULT_VECTOR = {
            0.1, 0.0, 1000.0, 0.0, 0.0, 0.01, 0.01, 0.0, 0.0, 10000.0
    };

    public record OrderbookRow(String timestamp, double bidPrice1, double askPrice1,
                               double bidVol1, double askVol1) {}

    public record ComputedFeatures(
            String timestamp,
            int sampleIndex,
            double bestBid,
            double bestAsk,
            double midPrice,
            double spread,
            double spreadZ,
            double bidDepthTop5,
            double depthZ,
            double midReturn,
            double midPriceVolatility20,
            double spreadVolatility20,
            double midPriceMomentum5,
            double depthMomentum10,
            double depthVsSpreadRatio
    ) {
        public float[] toVector() {
            return new float[]{
                    (float) spread,
                    (float) spreadZ,
                    (float) bidDepthTop5,
                    (float) depthZ,
                    (float) midReturn,
                    (float) midPriceVolatility20,
                    (float) spreadVolatility20,
                    (float) midPriceMomentum5,
                    (float) depthMomentum10,
                    (float) depthVsSpreadRatio
            };
        }
    }

    private record BufferEntry(double midPrice, double spread, double bidDepth, float[] vector) {}

    private final List<OrderbookRow> sampleData = new ArrayList<>();
    private final List<BufferEntry> dataBuffer = new ArrayList<>();
    private final List<Double> priceHistory = new ArrayList<>();
    private int cursor = 0;

    @PostConstruct
    void init() {
        loadSampleData();
        seedInitialBuffer();
    }

    /**
     * Creates an isolated non-singleton engine loaded with sample_data.csv so
     * benchmarks never mutate the live LiquidityMonitorService feature buffer.
     */
    public static LiquidityFeatureEngine createIsolatedInstance() {
        LiquidityFeatureEngine engine = new LiquidityFeatureEngine();
        engine.init();
        return engine;
    }

    private void loadSampleData() {
        sampleData.clear();
        try {
            ClassPathResource res = new ClassPathResource("data/sample_data.csv");
            if (res.exists()) {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(res.getInputStream(), StandardCharsets.UTF_8))) {
                    String header = br.readLine();
                    if (header != null) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            line = line.trim();
                            if (line.isEmpty()) continue;
                            String[] parts = line.split(",");
                            if (parts.length >= 5) {
                                sampleData.add(new OrderbookRow(
                                        parts[0].trim(),
                                        Double.parseDouble(parts[1].trim()),
                                        Double.parseDouble(parts[2].trim()),
                                        Double.parseDouble(parts[3].trim()),
                                        Double.parseDouble(parts[4].trim())
                                ));
                            }
                        }
                    }
                }
                log.info("Loaded {} orderbook ticks from classpath:data/sample_data.csv", sampleData.size());
                return;
            }
        } catch (Exception e) {
            log.warn("Failed reading sample_data.csv, falling back to synthetic dataset: {}", e.getMessage());
        }
        // Fallback matching app.py synthetic dataset
        for (int i = 0; i < 20; i++) {
            double bid = 100.0 - i * 0.01;
            double ask = 100.05 + i * 0.01;
            double bVol = 1500.0 - i * 50.0;
            double aVol = 1200.0 - i * 50.0;
            if (i == 5) { bVol = 100.0; ask = 100.50; }
            if (i == 12) { bVol = 50.0; ask = 101.00; }
            sampleData.add(new OrderbookRow(
                    String.format("2024-01-01T00:00:%02d", i), bid, ask, bVol, aVol));
        }
    }

    private synchronized void seedInitialBuffer() {
        int seedCount = Math.min(5, sampleData.size());
        for (int i = 0; i < seedCount; i++) {
            ingestRow(sampleData.get(i), i);
        }
        cursor = seedCount % Math.max(1, sampleData.size());
    }

    public synchronized ComputedFeatures ingestSample(Integer requestedIndex, boolean sequential) {
        if (requestedIndex != null && !sampleData.isEmpty()
                && requestedIndex >= 0 && requestedIndex < sampleData.size()) {
            return ingestRow(sampleData.get(requestedIndex), requestedIndex);
        }
        if (sequential && !sampleData.isEmpty()) {
            int idx = cursor;
            cursor = (cursor + 1) % sampleData.size();
            return ingestRow(sampleData.get(idx), idx);
        }
        return ingestSimulatedTick();
    }

    private ComputedFeatures ingestSimulatedTick() {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        if (rng.nextDouble() < 0.80) {
            // 80% No Liquidity Gap: alternate randomly between calm and volatile-but-liquid regimes
            String noGapScenario = rng.nextDouble() < 0.75 ? "NORMAL" : "VOLATILE_TREND";
            return ingestScenario(noGapScenario);
        }
        // 20% Liquidity Gap: randomly distribute across gap-inducing market shocks
        String[] gapScenarios = {"SPREAD_SPIKE", "DEPTH_COLLAPSE", "CHAOTIC_SHOCK"};
        return ingestScenario(gapScenarios[rng.nextInt(gapScenarios.length)]);
    }

    public synchronized ComputedFeatures ingestCustom(double bidPrice, double askPrice,
                                                     double bidVol, double askVol, String timestamp) {
        String ts = (timestamp != null && !timestamp.isBlank()) ? timestamp : Instant.now().toString();
        return ingestRow(new OrderbookRow(ts, bidPrice, askPrice, bidVol, askVol), -1);
    }

    public synchronized ComputedFeatures ingestScenario(String scenario) {
        double lastMid = priceHistory.isEmpty() ? 100.0 : priceHistory.get(priceHistory.size() - 1);
        double bid = lastMid - 0.02;
        double ask = lastMid + 0.02;
        double bidVol = 950.0;
        double askVol = 980.0;

        String key = scenario == null ? "NORMAL" : scenario.trim().toUpperCase();
        switch (key) {
            case "SPREAD_SPIKE" -> {
                bid = lastMid - 0.80;
                ask = lastMid + 0.90;
                bidVol = 60.0;
                askVol = 50.0;
            }
            case "DEPTH_COLLAPSE" -> {
                bid = lastMid - 0.30;
                ask = lastMid + 0.35;
                bidVol = 45.0;
                askVol = 40.0;
            }
            case "VOLATILE_TREND" -> {
                double drift = 0.85 + ThreadLocalRandom.current().nextDouble(0.2, 0.6);
                bid = lastMid + drift - 0.03;
                ask = lastMid + drift + 0.03;
                bidVol = 650.0;
                askVol = 700.0;
            }
            case "CHAOTIC_SHOCK" -> {
                double jump = ThreadLocalRandom.current().nextBoolean() ? 1.4 : -1.4;
                bid = lastMid + jump - 0.50;
                ask = lastMid + jump + 0.60;
                bidVol = 60.0;
                askVol = 55.0;
            }
            default -> {
                double jitter = ThreadLocalRandom.current().nextDouble(-0.02, 0.02);
                bid = lastMid + jitter - 0.02;
                ask = lastMid + jitter + 0.02;
                bidVol = 900.0 + ThreadLocalRandom.current().nextDouble(-60, 60);
                askVol = 950.0 + ThreadLocalRandom.current().nextDouble(-60, 60);
            }
        }
        return ingestCustom(bid, ask, bidVol, askVol, Instant.now().toString());
    }

    private ComputedFeatures ingestRow(OrderbookRow row, int sampleIndex) {
        double bestBid = row.bidPrice1();
        double bestAsk = row.askPrice1();
        double spread = Math.max(0.0, bestAsk - bestBid);
        double midPrice = (bestAsk + bestBid) / 2.0;
        double bidDepth = row.bidVol1();

        double spreadZ = 0.0;
        double depthZ = 0.0;
        double midVol20 = 0.01;
        double spreadVol20 = 0.01;
        double midMom5 = 0.0;
        double depthMom10 = 0.0;

        int n = dataBuffer.size();
        if (n >= 20) {
            List<BufferEntry> recent = dataBuffer.subList(n - 20, n);
            double[] prices = new double[20];
            double[] spreads = new double[20];
            double[] depths = new double[20];
            for (int i = 0; i < 20; i++) {
                prices[i] = recent.get(i).midPrice();
                spreads[i] = recent.get(i).spread();
                depths[i] = recent.get(i).bidDepth();
            }
            double spreadMean = mean(spreads);
            double spreadStd = std(spreads, spreadMean);
            spreadZ = (spread - spreadMean) / (spreadStd + 1e-8);

            double depthMean = mean(depths);
            double depthStd = std(depths, depthMean);
            depthZ = (bidDepth - depthMean) / (depthStd + 1e-8);

            double priceMean = mean(prices);
            midVol20 = std(prices, priceMean);
            spreadVol20 = spreadStd;

            BufferEntry b5 = dataBuffer.get(n - 5);
            midMom5 = b5.midPrice() != 0.0 ? (midPrice - b5.midPrice()) / b5.midPrice() : 0.0;

            BufferEntry b10 = dataBuffer.get(n - 10);
            depthMom10 = (bidDepth - b10.bidDepth()) / (b10.bidDepth() + 1e-8);
        }

        double midReturn = 0.0;
        if (n >= 2) {
            double prevMid = dataBuffer.get(n - 1).midPrice();
            if (prevMid != 0.0) {
                midReturn = (midPrice - prevMid) / prevMid;
            }
        }

        double depthVsSpread = bidDepth / (spread + 1e-8);
        String ts = (row.timestamp() != null && !row.timestamp().isBlank())
                ? row.timestamp() : Instant.now().toString();

        ComputedFeatures features = new ComputedFeatures(
                ts, sampleIndex, bestBid, bestAsk, midPrice, spread, spreadZ,
                bidDepth, depthZ, midReturn, midVol20, spreadVol20,
                midMom5, depthMom10, depthVsSpread
        );

        dataBuffer.add(new BufferEntry(midPrice, spread, bidDepth, features.toVector()));
        if (dataBuffer.size() > MAX_BUFFER) {
            dataBuffer.remove(0);
        }

        if (midPrice > 0) {
            priceHistory.add(midPrice);
            if (priceHistory.size() > MAX_BUFFER) {
                priceHistory.remove(0);
            }
        }

        return features;
    }

    public synchronized float[] prepareSequence() {
        float[] tensor = new float[SEQUENCE_LENGTH * NUM_FEATURES];
        if (dataBuffer.size() >= SEQUENCE_LENGTH) {
            int start = dataBuffer.size() - SEQUENCE_LENGTH;
            for (int t = 0; t < SEQUENCE_LENGTH; t++) {
                float[] vec = dataBuffer.get(start + t).vector();
                System.arraycopy(vec, 0, tensor, t * NUM_FEATURES, NUM_FEATURES);
            }
        } else {
            for (int t = 0; t < SEQUENCE_LENGTH; t++) {
                for (int f = 0; f < NUM_FEATURES; f++) {
                    tensor[t * NUM_FEATURES + f] = (float) DEFAULT_VECTOR[f];
                }
            }
        }
        return tensor;
    }

    public synchronized List<Double> recentPrices(int maxCount) {
        int size = priceHistory.size();
        int from = Math.max(0, size - maxCount);
        return new ArrayList<>(priceHistory.subList(from, size));
    }

    public synchronized void clear() {
        dataBuffer.clear();
        priceHistory.clear();
        cursor = 0;
        seedInitialBuffer();
    }

    public synchronized int getBufferSize() { return dataBuffer.size(); }
    public synchronized int getSampleDataSize() { return sampleData.size(); }
    public synchronized int getPriceHistorySize() { return priceHistory.size(); }

    private static double mean(double[] arr) {
        double sum = 0.0;
        for (double v : arr) sum += v;
        return sum / arr.length;
    }

    private static double std(double[] arr, double mean) {
        if (arr.length <= 1) return 0.01;
        double sq = 0.0;
        for (double v : arr) {
            double d = v - mean;
            sq += d * d;
        }
        return Math.sqrt(sq / arr.length);
    }
}
