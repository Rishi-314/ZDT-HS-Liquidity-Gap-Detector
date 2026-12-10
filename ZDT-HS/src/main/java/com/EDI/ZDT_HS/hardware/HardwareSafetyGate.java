package com.EDI.ZDT_HS.hardware;

import com.EDI.ZDT_HS.config.ZdtConfig;
import com.EDI.ZDT_HS.governance.AuditWriter;
import com.EDI.ZDT_HS.governance.SwapDeniedException;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Gate 3 of the Three-Gate Admission Check: enforces thermal safety (< 80°C
 * measured & predicted post-swap peak) and dual-session RAM headroom server-side.
 */
@Component
public class HardwareSafetyGate {

    public record GateResult(
            boolean passed,
            String status,
            String reason,
            HardwareMonitoringService.SwapAdmissionEvaluation evaluation
    ) {}

    private final HardwareMonitoringService hardwareService;
    private final ZdtConfig zdtConfig;
    private final AuditWriter audit;

    public HardwareSafetyGate(HardwareMonitoringService hardwareService,
                              ZdtConfig zdtConfig,
                              AuditWriter audit) {
        this.hardwareService = hardwareService;
        this.zdtConfig = zdtConfig;
        this.audit = audit;
    }

    public GateResult evaluate(String versionId, boolean isSelfHealing) {
        if (zdtConfig.getHardware() != null && !zdtConfig.getHardware().isGateEnabled()) {
            return new GateResult(true, "DISABLED", "Hardware safety gate disabled", null);
        }
        HardwareMonitoringService.SwapAdmissionEvaluation eval =
                hardwareService.evaluateSwapAdmission(versionId, isSelfHealing);
        return new GateResult(eval.allowed(), eval.status(), eval.reason(), eval);
    }

    public void assertCanSwap(String versionId, boolean isSelfHealing) {
        GateResult res = evaluate(versionId, isSelfHealing);
        if ("DISABLED".equals(res.status())) {
            return;
        }

        HardwareMonitoringService.SwapAdmissionEvaluation eval = res.evaluation();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", res.status());
        payload.put("reason", res.reason());
        payload.put("selfHealing", isSelfHealing);
        if (eval != null) {
            if (eval.cpuTempC() != null) payload.put("cpuTempC", eval.cpuTempC());
            if (eval.predictedPostSwapPeakTempC() != null) {
                payload.put("predictedPostSwapPeakTempC", eval.predictedPostSwapPeakTempC());
            }
            if (eval.availableRamHeadroomBytes() != null) {
                payload.put("availableRamHeadroomBytes", eval.availableRamHeadroomBytes());
            }
            payload.put("estimatedDualSessionRamBytes", eval.estimatedDualSessionRamBytes());
            payload.put("effectiveDrainDeadlineMs", eval.effectiveDrainDeadlineMs());
            payload.put("cpuClockRatio", eval.cpuClockRatio());
        }

        if (!res.passed()) {
            audit.append("HARDWARE_GATE_DENIED", versionId, "system", payload);
            throw new SwapDeniedException(versionId, res.reason());
        }

        audit.append("HARDWARE_GATE_APPROVED", versionId, "system", payload);
    }
}
