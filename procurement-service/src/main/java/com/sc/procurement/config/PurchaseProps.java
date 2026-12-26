package com.sc.procurement.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Component;

@Component
@RefreshScope
public class PurchaseProps {
    @Value("${purchase.confirm-remind-delay-level:16}")
    private int confirmRemindDelayLevel;

    @Value("${purchase.confirm-timeout-hours:48}")
    private int confirmTimeoutHours;

    public int getConfirmRemindDelayLevel() { return confirmRemindDelayLevel; }
    public void setConfirmRemindDelayLevel(int v) { this.confirmRemindDelayLevel = v; }
    public int getConfirmTimeoutHours() { return confirmTimeoutHours; }
    public void setConfirmTimeoutHours(int v) { this.confirmTimeoutHours = v; }
}
