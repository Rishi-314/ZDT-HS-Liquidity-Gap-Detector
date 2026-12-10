package com.EDI.ZDT_HS.assessment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "zdt.assessment")
public class AssessmentGateProperties {

    private Gate gate = new Gate();

    public Gate getGate() { return gate; }
    public void setGate(Gate gate) { this.gate = gate; }

    public static class Gate {
        private boolean enabled = false;
        private boolean warningBlocks = false;
        private double minComplianceScore = 70.0;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public boolean isWarningBlocks() { return warningBlocks; }
        public void setWarningBlocks(boolean warningBlocks) { this.warningBlocks = warningBlocks; }

        public double getMinComplianceScore() { return minComplianceScore; }
        public void setMinComplianceScore(double minComplianceScore) { this.minComplianceScore = minComplianceScore; }
    }
}
