package com.EDI.ZDT_HS.hardware;

import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.lifecycle.NaiveVersionManager;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HardwareMonitoringServiceTest {

    private HardwareMonitoringService newService() {
        NaiveVersionManager mockManager = Mockito.mock(NaiveVersionManager.class);
        ZdtConfig config = new ZdtConfig();
        return new HardwareMonitoringService(mockManager, config);
    }

    private HardwareMonitoringService.RawSensorReading sensors(Double tempC, Double clockMhz, Double pfRate) {
        return new HardwareMonitoringService.RawSensorReading(
                tempC,
                tempC != null ? "LibreHardwareMonitor (CPU Package)" : "Sensor Provider Offline",
                tempC != null,
                tempC != null ? "ONLINE" : "SENSOR_PROVIDER_OFFLINE",
                "http://127.0.0.1:8085/data.json",
                8085,
                tempC != null,
                tempC != null,
                tempC != null ? 8085 : null,
                tempC != null ? "CPU Package" : null,
                tempC != null ? null : "Connection refused",
                clockMhz,
                4000.0,
                clockMhz != null ? "TestClock" : "Unavailable",
                pfRate,
                pfRate != null ? "TestPF" : "Unavailable",
                256L * 1024 * 1024
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void normalBelow68WithSufficientRam() {
        HardwareMonitoringService svc = newService();
        HardwareMonitoringService.ModelInspection modelInfo =
                new HardwareMonitoringService.ModelInspection("liquidity-tcn", 4, "FP32", false, 2L * 1024 * 1024);

        Map<String, Object> snap = svc.evaluateSnapshot(
                1000L, 62.5, 0.10, 6.0,
                sensors(62.5, 3600.0, 1200.0),
                16L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                50.0, "OperatingSystemMXBean",
                128L * 1024 * 1024, 64L * 1024 * 1024,
                256L * 1024 * 1024, 5.0, modelInfo
        );

        Map<String, Object> safety = (Map<String, Object>) snap.get("safety");
        Map<String, Object> predictive = (Map<String, Object>) snap.get("predictive");
        Map<String, Object> sources = (Map<String, Object>) snap.get("sensorSources");

        assertEquals("NORMAL", safety.get("healthStatus"));
        assertEquals(Boolean.TRUE, safety.get("normalAdmissionAllowed"));
        assertEquals(Boolean.FALSE, safety.get("selfHealingTriggered"));
        assertEquals("RESTORE_FP32_ELIGIBLE", safety.get("policyCondition"));
        assertEquals("UNAVAILABLE", safety.get("selfHealingStatus"));
        assertEquals("UNAVAILABLE", safety.get("recoveryStatus"));
        assertEquals("FP32", safety.get("modelPrecision"));
        assertEquals(63.0, (Double) predictive.get("predictedPostSwapPeakTempC"), 0.01);
        assertEquals(Boolean.TRUE, predictive.get("ramSufficient"));
        assertEquals(Boolean.TRUE, sources.get("temperatureProviderOnline"));
        assertEquals("CPU Package", sources.get("temperatureSensorLabel"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void warningAt78TriggersSelfHealingPolicyWhileRemainingUnavailable() {
        HardwareMonitoringService svc = newService();
        HardwareMonitoringService.ModelInspection modelInfo =
                new HardwareMonitoringService.ModelInspection("liquidity-tcn", 4, "FP32", false, 2L * 1024 * 1024);

        Map<String, Object> snap = svc.evaluateSnapshot(
                1000L, 78.5, 0.0, 0.0,
                sensors(78.5, 3500.0, 900.0),
                16L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                50.0, "OperatingSystemMXBean",
                128L * 1024 * 1024, 64L * 1024 * 1024,
                256L * 1024 * 1024, 5.0, modelInfo
        );

        Map<String, Object> safety = (Map<String, Object>) snap.get("safety");
        assertEquals("WARNING", safety.get("healthStatus"));
        assertEquals(Boolean.TRUE, safety.get("normalAdmissionAllowed"));
        assertEquals(Boolean.TRUE, safety.get("selfHealingTriggered"));
        assertEquals("TRIGGER_SELF_HEALING", safety.get("policyCondition"));
        assertEquals("UNAVAILABLE", safety.get("selfHealingStatus"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void criticalAt80DeniesNormalAdmission() {
        HardwareMonitoringService svc = newService();
        HardwareMonitoringService.ModelInspection modelInfo =
                new HardwareMonitoringService.ModelInspection("liquidity-tcn", 4, "FP32", false, 2L * 1024 * 1024);

        Map<String, Object> snap = svc.evaluateSnapshot(
                1000L, 80.2, 0.2, 12.0,
                sensors(80.2, 3100.0, 1500.0),
                16L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                50.0, "OperatingSystemMXBean",
                128L * 1024 * 1024, 64L * 1024 * 1024,
                256L * 1024 * 1024, 5.0, modelInfo
        );

        Map<String, Object> safety = (Map<String, Object>) snap.get("safety");
        assertEquals("CRITICAL", safety.get("healthStatus"));
        assertEquals(Boolean.FALSE, safety.get("normalAdmissionAllowed"));
        assertEquals("DENIED", safety.get("admissionStatusText"));
        assertEquals(Boolean.TRUE, safety.get("selfHealingTriggered"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void criticalWhenRamHeadroomIsInsufficient() {
        HardwareMonitoringService svc = newService();
        HardwareMonitoringService.ModelInspection modelInfo =
                new HardwareMonitoringService.ModelInspection("liquidity-tcn", 4, "FP32", false, 200L * 1024 * 1024);

        Map<String, Object> snap = svc.evaluateSnapshot(
                1000L, 55.0, 0.0, 0.0,
                sensors(55.0, 3200.0, 400.0),
                16L * 1024 * 1024 * 1024,
                100L * 1024 * 1024,
                15L * 1024 * 1024 * 1024,
                99.0, "OperatingSystemMXBean",
                128L * 1024 * 1024, 64L * 1024 * 1024,
                256L * 1024 * 1024, 5.0, modelInfo
        );

        Map<String, Object> safety = (Map<String, Object>) snap.get("safety");
        Map<String, Object> predictive = (Map<String, Object>) snap.get("predictive");
        assertEquals(Boolean.FALSE, predictive.get("ramSufficient"));
        assertTrue((Long) predictive.get("availableRamHeadroomBytes") < 0);
        assertEquals("CRITICAL", safety.get("healthStatus"));
        assertEquals(Boolean.FALSE, safety.get("normalAdmissionAllowed"));
        assertEquals(Boolean.TRUE, safety.get("selfHealingTriggered"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void offlineProviderPropagatesNullWithoutFabricatingValues() {
        HardwareMonitoringService svc = newService();
        HardwareMonitoringService.ModelInspection modelInfo =
                new HardwareMonitoringService.ModelInspection("liquidity-tcn", 4, "FP32", false, 2L * 1024 * 1024);

        Map<String, Object> snap = svc.evaluateSnapshot(
                1000L, null, null, null,
                sensors(null, 3400.0, 500.0),
                16L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                8L * 1024 * 1024 * 1024,
                50.0, "OperatingSystemMXBean",
                128L * 1024 * 1024, 64L * 1024 * 1024,
                256L * 1024 * 1024, 5.0, modelInfo
        );

        Map<String, Object> metrics = (Map<String, Object>) snap.get("metrics");
        Map<String, Object> predictive = (Map<String, Object>) snap.get("predictive");
        Map<String, Object> safety = (Map<String, Object>) snap.get("safety");
        Map<String, Object> sources = (Map<String, Object>) snap.get("sensorSources");

        assertNull(metrics.get("cpuTempC"));
        assertNull(metrics.get("heatingRateCPerSec"));
        assertNull(predictive.get("predictedPostSwapPeakTempC"));
        assertNull(safety.get("normalAdmissionAllowed"));
        assertEquals("WARNING", safety.get("healthStatus"));
        assertEquals("SENSOR_PROVIDER_OFFLINE", safety.get("policyCondition"));
        assertEquals(Boolean.FALSE, sources.get("temperatureProviderOnline"));
        assertEquals("Sensor Provider Offline", sources.get("temperatureSource"));
    }

    @Test
    void parsesIntelCpuPackageAndIgnoresGpuTemperature() {
        HardwareMonitoringService svc = newService();
        String json = """
                {
                  "id": 0,
                  "Text": "Sensor",
                  "Children": [
                    {
                      "id": 1,
                      "Text": "WORKSTATION",
                      "Children": [
                        {
                          "id": 2,
                          "Text": "NVIDIA GeForce RTX 4070",
                          "ImageURL": "images_icon/nvidia.png",
                          "Children": [
                            {
                              "id": 3,
                              "Text": "Temperatures",
                              "Children": [
                                { "Text": "GPU Core", "Value": "88.0 °C", "Type": "Temperature", "SensorId": "/gpu-nvidia/0/temperature/0" }
                              ]
                            }
                          ]
                        },
                        {
                          "id": 4,
                          "Text": "Intel Core i7-13700K",
                          "ImageURL": "images_icon/cpu.png",
                          "Children": [
                            {
                              "id": 5,
                              "Text": "Temperatures",
                              "ImageURL": "images_icon/temperature.png",
                              "Children": [
                                { "Text": "Core Average", "Value": "54.0 °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/10" },
                                { "Text": "CPU Package", "Value": "57.5 °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/11" }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """;

        HardwareMonitoringService.LhmTempResult res = svc.parseLibreHardwareMonitorJson(json, 1234L);
        assertTrue(res.providerOnline());
        assertEquals("ONLINE", res.providerStatus());
        assertEquals(57.5, res.cpuTempC(), 0.01);
        assertEquals("CPU Package", res.sensorLabel());
    }

    @Test
    void parsesAmdCoreAverageAndFallsBackToAveragedCores() {
        HardwareMonitoringService svc = newService();
        String amdJson = """
                {
                  "Text": "Sensor",
                  "Children": [{
                    "Text": "AMD Ryzen 7 5800X",
                    "ImageURL": "images_icon/cpu.png",
                    "Children": [{
                      "Text": "Temperatures",
                      "Children": [
                        { "Text": "Core (Tctl/Tdie)", "Value": "61,2 °C", "Type": "Temperature", "SensorId": "/amdcpu/0/temperature/2" }
                      ]
                    }]
                  }]
                }
                """;
        HardwareMonitoringService.LhmTempResult amdRes = svc.parseLibreHardwareMonitorJson(amdJson, 2000L);
        assertTrue(amdRes.providerOnline());
        assertEquals(61.2, amdRes.cpuTempC(), 0.01);
        assertEquals("Core (Tctl/Tdie)", amdRes.sensorLabel());

        String coresOnlyJson = """
                {
                  "Text": "Sensor",
                  "Children": [{
                    "Text": "Intel Xeon",
                    "ImageURL": "images_icon/cpu.png",
                    "Children": [{
                      "Text": "Temperatures",
                      "Children": [
                        { "Text": "Core #1", "Value": "50.0 °C", "Type": "Temperature" },
                        { "Text": "Core #2", "Value": "54.0 °C", "Type": "Temperature" }
                      ]
                    }]
                  }]
                }
                """;
        HardwareMonitoringService.LhmTempResult coreAvgRes = svc.parseLibreHardwareMonitorJson(coresOnlyJson, 3000L);
        assertTrue(coreAvgRes.providerOnline());
        assertEquals(52.0, coreAvgRes.cpuTempC(), 0.01);
        assertTrue(coreAvgRes.sensorLabel().contains("Core Average"));
    }

    @Test
    void parsesFahrenheitAndRejectsInvalidTemperatures() {
        assertEquals(60.0, HardwareMonitoringService.parseTemperatureCelsius("140.0 °F"), 0.01);
        assertEquals(48.3, HardwareMonitoringService.parseTemperatureCelsius("48,3 °C"), 0.01);
        assertNull(HardwareMonitoringService.parseTemperatureCelsius("-"));
        assertNull(HardwareMonitoringService.parseTemperatureCelsius("0.0 °C"));
        assertNull(HardwareMonitoringService.parseTemperatureCelsius("200.0 °C"));
    }

    @Test
    void heatingRateSlopeComputedAccuratelyAcrossSamples() {
        HardwareMonitoringService svc = newService();
        assertNull(svc.updateAndComputeHeatingRate(1000L, 60.0));
        Double rate = svc.updateAndComputeHeatingRate(2000L, 61.0);
        assertNotNull(rate);
        assertEquals(1.0, rate, 0.001);
        Double rate2 = svc.updateAndComputeHeatingRate(3000L, 62.0);
        assertNotNull(rate2);
        assertEquals(1.0, rate2, 0.001);
    }

    @Test
    void windowsProbeParsingAndPortDiscoveryWork() {
        HardwareMonitoringService svc = newService();
        svc.parseWindowsProbeLine("3450.5|3600.0|ProcessorInformation|1000|10000000|500.0|PerfRawData_PerfOS_Memory|268435456|true|9090|9090|true|C:\\LHM\\LibreHardwareMonitor.config");
        svc.parseWindowsProbeLine("3500.0|3600.0|ProcessorInformation|1500|15000000|500.0|PerfRawData_PerfOS_Memory|268435456|true|9090|9090|true|C:\\LHM\\LibreHardwareMonitor.config");
        Map<String, Object> snap = svc.currentSnapshot(false);
        assertNotNull(snap);

        var urls = svc.buildCandidateLhmUrls(new HardwareMonitoringService.LhmDiscovery(true, 9090, 8086, true, null));
        assertTrue(urls.contains("http://127.0.0.1:9090/data.json"));
        assertTrue(urls.contains("http://127.0.0.1:8086/data.json"));
        assertTrue(urls.contains("http://127.0.0.1:8085/data.json"));
        assertEquals("http://127.0.0.1:9090/data.json", urls.get(0));
    }

    @Test
    void extractsAllCpuSensorsClockLoadPowerVoltageAndHandlesInvalidJson() {
        HardwareMonitoringService svc = newService();
        String fullJson = """
                {
                  "Text": "Sensor",
                  "Children": [{
                    "Text": "Intel Core i7-13700H",
                    "ImageURL": "images_icon/cpu.png",
                    "Children": [
                      {
                        "Text": "Temperatures",
                        "Children": [
                          { "Text": "CPU Package", "Value": "63.0 °C", "Min": "45.0 °C", "Max": "75.0 °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/10" },
                          { "Text": "Core Average", "Value": "59.5 °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/11" },
                          { "Text": "CPU Core #1", "Value": "58.0 °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/0" },
                          { "Text": "CPU Core #2", "Value": "61.0 °C", "Type": "Temperature", "SensorId": "/intelcpu/0/temperature/1" }
                        ]
                      },
                      {
                        "Text": "Clocks",
                        "Children": [
                          { "Text": "Bus Speed", "Value": "99.8 MHz", "Type": "Clock", "SensorId": "/intelcpu/0/clock/0" },
                          { "Text": "CPU Core #1", "Value": "3600.0 MHz", "Max": "4800.0 MHz", "Type": "Clock", "SensorId": "/intelcpu/0/clock/1" },
                          { "Text": "CPU Core #2", "Value": "3800.0 MHz", "Max": "4800.0 MHz", "Type": "Clock", "SensorId": "/intelcpu/0/clock/2" }
                        ]
                      },
                      {
                        "Text": "Load",
                        "Children": [
                          { "Text": "CPU Total", "Value": "24.5 %", "Type": "Load", "SensorId": "/intelcpu/0/load/0" }
                        ]
                      },
                      {
                        "Text": "Powers",
                        "Children": [
                          { "Text": "CPU Package", "Value": "28.4 W", "Type": "Power", "SensorId": "/intelcpu/0/power/0" }
                        ]
                      },
                      {
                        "Text": "Voltages",
                        "Children": [
                          { "Text": "CPU Core", "Value": "1.052 V", "Type": "Voltage", "SensorId": "/intelcpu/0/voltage/0" }
                        ]
                      }
                    ]
                  }]
                }
                """;

        HardwareMonitoringService.LhmTempResult res = svc.parseLibreHardwareMonitorJson(fullJson, 5000L);
        assertTrue(res.providerOnline());
        assertEquals("ONLINE", res.providerStatus());
        assertEquals(63.0, res.cpuTempC(), 0.01);
        assertEquals(63.0, res.cpuPackageTempC(), 0.01);
        assertEquals(59.5, res.coreAverageTempC(), 0.01);
        assertEquals(2, res.cpuCoreTemps().size());
        assertEquals(3700.0, res.lhmCpuClockMhz(), 0.1);
        assertEquals(4800.0, res.lhmCpuMaxClockMhz(), 0.1);
        assertEquals(24.5, res.cpuLoadPct(), 0.1);
        assertEquals(28.4, res.cpuPackagePowerW(), 0.01);
        assertEquals(1.052, res.cpuCoreVoltageV(), 0.001);
        assertFalse(res.otherCpuSensors().isEmpty());

        HardwareMonitoringService.LhmTempResult invalid = svc.parseLibreHardwareMonitorJson("{bad json", 6000L);
        assertFalse(invalid.providerOnline());
        assertNull(invalid.cpuTempC());

        HardwareMonitoringService.LhmTempResult noSensor = svc.parseLibreHardwareMonitorJson("{\"Text\":\"Root\",\"Children\":[]}", 7000L);
        assertTrue(noSensor.providerOnline());
        assertEquals("NO_CPU_SENSOR", noSensor.providerStatus());
        assertNull(noSensor.cpuTempC());
    }

    @Test
    @SuppressWarnings("unchecked")
    void liveHttpLoopbackEndpointIntegratesEndToEndAndBuildsRollingHistory() throws Exception {
        String sampleJson = """
                {
                  "Text": "Sensor",
                  "Children": [{
                    "Text": "AMD Ryzen 9 7950X",
                    "ImageURL": "images_icon/cpu.png",
                    "Children": [{
                      "Text": "Temperatures",
                      "Children": [
                        { "Text": "Core Average", "Value": "64.2 °C", "Type": "Temperature", "SensorId": "/amdcpu/0/temperature/1" },
                        { "Text": "CPU Core #1", "Value": "63.0 °C", "Type": "Temperature", "SensorId": "/amdcpu/0/temperature/2" },
                        { "Text": "CPU Core #2", "Value": "65.4 °C", "Type": "Temperature", "SensorId": "/amdcpu/0/temperature/3" }
                      ]
                    }, {
                      "Text": "Clocks",
                      "Children": [
                        { "Text": "CPU Core #1", "Value": "4.20 GHz", "Max": "5.10 GHz", "Type": "Clock", "SensorId": "/amdcpu/0/clock/1" }
                      ]
                    }]
                  }]
                }
                """;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/data.json", exchange -> {
            byte[] bytes = sampleJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String prevProp = System.getProperty("zdt.hardware.lhm-url");
        HardwareMonitoringService svc = newService();
        try {
            int port = server.getAddress().getPort();
            System.setProperty("zdt.hardware.lhm-url", "http://127.0.0.1:" + port + "/data.json");
            svc.start();
            long deadline = System.currentTimeMillis() + 3000L;
            Map<String, Object> snap = null;
            while (System.currentTimeMillis() < deadline) {
                svc.sampleOnce();
                snap = svc.currentSnapshot(true);
                Map<String, Object> metrics = (Map<String, Object>) snap.get("metrics");
                if (metrics.get("cpuTempC") != null) {
                    break;
                }
                Thread.sleep(100);
            }
            assertNotNull(snap);
            Map<String, Object> metrics = (Map<String, Object>) snap.get("metrics");
            Map<String, Object> sources = (Map<String, Object>) snap.get("sensorSources");
            List<?> history = (List<?>) snap.get("history");

            assertEquals(64.2, (Double) metrics.get("cpuTempC"), 0.01);
            assertEquals(4200.0, (Double) metrics.get("cpuClockMhz"), 0.1);
            assertEquals(Boolean.TRUE, sources.get("temperatureProviderOnline"));
            assertNotNull(sources.get("lastSuccessfulSensorUpdateMs"));
            assertNotNull(history);
            assertFalse(history.isEmpty());
        } finally {
            svc.stop();
            server.stop(0);
            if (prevProp == null) {
                System.clearProperty("zdt.hardware.lhm-url");
            } else {
                System.setProperty("zdt.hardware.lhm-url", prevProp);
            }
        }
    }
}
