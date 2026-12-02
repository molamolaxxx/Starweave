package com.mola.cmd.proxy.app.acp;

public class ContextContinuationConfig {
    private boolean enabled;
    private int thresholdPercent = 40;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public int getThresholdPercent() {
        return thresholdPercent >= 1 && thresholdPercent <= 100 ? thresholdPercent : 40;
    }

    public void setThresholdPercent(int thresholdPercent) {
        this.thresholdPercent = thresholdPercent;
    }
}
