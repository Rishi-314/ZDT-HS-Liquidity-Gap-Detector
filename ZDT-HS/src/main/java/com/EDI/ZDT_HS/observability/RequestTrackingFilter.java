package com.EDI.ZDT_HS.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class RequestTrackingFilter extends OncePerRequestFilter {

    private static final long WINDOW_MS = 60_000;
    private static final int TICKER_SIZE = 30;

    private final ConcurrentLinkedDeque<RequestStat> window = new ConcurrentLinkedDeque<>();
    private final AtomicInteger inFlight = new AtomicInteger(0);

    public record RequestStat(long timestamp, long latencyMicros,
                              String path, String method, int status) {}

    public record Snapshot(int reqLastSecond,
                           double reqPerSecondTenSec,
                           long p50Micros, long p95Micros, long p99Micros,
                           int inFlight,
                           int totalLastMinute,
                           List<RequestStat> recent) {}

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp,
                                    FilterChain chain) throws ServletException, IOException {
        String path = req.getRequestURI();
        if (path.startsWith("/actuator") || path.startsWith("/api/dashboard")
                || path.startsWith("/api/liquidity/monitor")
                || path.startsWith("/api/hardware")
                || path.startsWith("/api/benchmark")
                || path.startsWith("/h2-console")
                || path.endsWith(".html") || path.endsWith(".js")
                || path.endsWith(".css") || path.endsWith(".ico")) {
            chain.doFilter(req, resp);
            return;
        }

        long start = System.nanoTime();
        inFlight.incrementAndGet();
        try {
            chain.doFilter(req, resp);
        } finally {
            inFlight.decrementAndGet();
            long micros = (System.nanoTime() - start) / 1000;
            window.addLast(new RequestStat(
                    System.currentTimeMillis(), micros, path,
                    req.getMethod(), resp.getStatus()));
            pruneOld();
        }
    }

    private void pruneOld() {
        long cutoff = System.currentTimeMillis() - WINDOW_MS;
        while (!window.isEmpty() && window.peekFirst().timestamp() < cutoff) {
            window.pollFirst();
        }
        // safety cap
        while (window.size() > 20_000) {
            window.pollFirst();
        }
    }

    public Snapshot snapshot() {
        long now = System.currentTimeMillis();
        long oneSecAgo = now - 1_000;
        long tenSecAgo = now - 10_000;

        int lastSecond = 0;
        int lastTen = 0;
        List<Long> latencies = new ArrayList<>();
        for (RequestStat s : window) {
            if (s.timestamp() >= tenSecAgo) {
                lastTen++;
                latencies.add(s.latencyMicros());
            }
            if (s.timestamp() >= oneSecAgo) lastSecond++;
        }
        Collections.sort(latencies);

        int totalLastMinute = window.size();
        double rps10 = lastTen / 10.0;

        List<RequestStat> recent = new ArrayList<>(window);
        Collections.reverse(recent);
        if (recent.size() > TICKER_SIZE) recent = recent.subList(0, TICKER_SIZE);

        return new Snapshot(
                lastSecond,
                Math.round(rps10 * 10.0) / 10.0,
                percentile(latencies, 50),
                percentile(latencies, 95),
                percentile(latencies, 99),
                inFlight.get(),
                totalLastMinute,
                recent
        );
    }

    private long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }
}
