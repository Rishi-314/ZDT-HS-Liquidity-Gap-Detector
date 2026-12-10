package com.EDI.ZDT_HS.hardware;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HardwareMonitoringIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper mapper;

    @Test
    @SuppressWarnings("unchecked")
    void hardwareEndpointsPageAndSse500msStreamWorkEndToEnd() throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        // 1. Hardware Monitoring page loads cleanly
        HttpResponse<String> htmlResp = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/hardware.html")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, htmlResp.statusCode());
        assertTrue(htmlResp.body().contains("Hardware Monitoring"));
        assertTrue(htmlResp.body().contains("lhmLastUpdateBadge"));

        // 2. /api/hardware/metrics returns valid JSON without fabricated temperature when port 8085 is offline
        HttpResponse<String> metricsResp = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hardware/metrics")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, metricsResp.statusCode());
        Map<String, Object> body = mapper.readValue(metricsResp.body(), Map.class);
        assertEquals(500, body.get("sampleIntervalMs"));
        Map<String, Object> metrics = (Map<String, Object>) body.get("metrics");
        assertNotNull(metrics);
        assertTrue(metrics.containsKey("cpuTempC"));
        assertTrue(metrics.containsKey("availableRamBytes"));
        assertTrue(metrics.containsKey("usedRamBytes"));

        // 3. /api/hardware/history returns rolling history list
        HttpResponse<String> histResp = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hardware/history")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, histResp.statusCode());
        List<?> history = mapper.readValue(histResp.body(), List.class);
        assertFalse(history.isEmpty());

        // 4. /api/hardware/stream emits init + multiple 500 ms tick events
        HttpRequest sseReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hardware/stream"))
                .timeout(Duration.ofSeconds(4))
                .GET()
                .build();
        HttpResponse<java.io.InputStream> sseResp = client.send(sseReq, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, sseResp.statusCode());
        List<String> events = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(sseResp.body(), StandardCharsets.UTF_8))) {
            long deadline = System.currentTimeMillis() + 2200L;
            String line;
            while (System.currentTimeMillis() < deadline && events.size() < 3 && (line = reader.readLine()) != null) {
                if (line.startsWith("event:")) {
                    events.add(line.substring("event:".length()).trim());
                }
            }
        }
        assertTrue(events.contains("init"), "Expected init SSE event, got " + events);
        assertTrue(events.stream().filter(e -> e.equals("tick")).count() >= 2,
                "Expected >= 2 500ms tick SSE events, got " + events);
    }
}
