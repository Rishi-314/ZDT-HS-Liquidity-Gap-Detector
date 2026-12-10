package com.EDI.ZDT_HS.liquidity;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Spectral market-regime analyzer and intelligent model router,
 * matching Liquidity Gap Detector's spectral_router.py logic.
 */
@Component
public class SpectralRouter {

    public record SpectralMetrics(double volatility, double trendStrength, double noiseLevel, double highFreqRatio) {}

    public record RoutingDecision(String selectedModel, String marketRegime, SpectralMetrics spectral) {}

    public SpectralMetrics analyze(List<Double> prices) {
        if (prices == null || prices.size() < 10) {
            return new SpectralMetrics(0.0, 0.0, 0.0, 0.0);
        }
        int n = prices.size() - 1;
        double[] returns = new double[n];
        for (int i = 0; i < n; i++) {
            double p0 = prices.get(i);
            double p1 = prices.get(i + 1);
            returns[i] = p0 != 0.0 ? (p1 - p0) / p0 : 0.0;
        }

        double mean = 0.0;
        for (double r : returns) mean += r;
        mean /= n;
        double var = 0.0;
        for (double r : returns) {
            double d = r - mean;
            var += d * d;
        }
        double volatility = Math.sqrt(var / n);

        int half = n / 2;
        if (half == 0) {
            return new SpectralMetrics(volatility, 0.0, 0.0, 0.0);
        }

        // Apply Hanning window matching np.hanning(n)
        double[] windowed = new double[n];
        for (int i = 0; i < n; i++) {
            double w = n > 1 ? 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (n - 1))) : 1.0;
            windowed[i] = returns[i] * w;
        }

        // Compute DFT power for k = 0 .. half - 1
        double[] power = new double[half];
        double totalPower = 0.0;
        for (int k = 0; k < half; k++) {
            double re = 0.0;
            double im = 0.0;
            double angleStep = -2.0 * Math.PI * k / n;
            for (int t = 0; t < n; t++) {
                double angle = angleStep * t;
                re += windowed[t] * Math.cos(angle);
                im += windowed[t] * Math.sin(angle);
            }
            power[k] = re * re + im * im;
            totalPower += power[k];
        }

        double trendStrength = 0.0;
        double highFreqRatio = 0.0;
        if (totalPower > 0.0) {
            for (int k = 0; k < half; k++) {
                double freq = half > 1 ? 0.5 * k / (half - 1) : 0.0;
                double norm = power[k] / totalPower;
                if (freq < 0.1) trendStrength += norm;
                if (freq > 0.35) highFreqRatio += norm;
            }
        }

        return new SpectralMetrics(volatility, trendStrength, 0.0, highFreqRatio);
    }

    public RoutingDecision route(List<Double> recentPrices, double spreadZ, double depthZ) {
        String regime = "NORMAL";
        String model = "tcn";
        SpectralMetrics metrics = new SpectralMetrics(0.0, 0.0, 0.0, 0.0);

        if (recentPrices != null && recentPrices.size() >= 50) {
            metrics = analyze(recentPrices);
            double vol = metrics.volatility();
            double trend = metrics.trendStrength();
            double noise = metrics.noiseLevel();

            if (vol > 0.005 && trend > 0.3) {
                regime = "TRENDING_VOLATILE";
                model = "lstm";
            } else if (noise > 0.4 || metrics.highFreqRatio() > 0.55) {
                regime = "NOISY";
                model = "hybrid";
            } else if (vol > 0.008) {
                regime = "CHAOTIC";
                model = "rnn";
            } else {
                regime = "NORMAL";
                model = "tcn";
            }
        }

        if ((Math.abs(spreadZ) > 3.0 || Math.abs(depthZ) > 3.0) && "tcn".equals(model)) {
            model = "rnn";
        }

        return new RoutingDecision(model, regime, metrics);
    }
}
