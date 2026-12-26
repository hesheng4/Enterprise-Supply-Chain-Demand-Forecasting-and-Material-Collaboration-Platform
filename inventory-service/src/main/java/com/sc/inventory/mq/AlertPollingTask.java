package com.sc.inventory.mq;

import com.sc.inventory.service.AlertService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AlertPollingTask {
    @Autowired
    private AlertService alertService;
    @Value("${alert.trigger-mode:mq}")
    private String triggerMode;

    @Scheduled(fixedDelayString = "${alert.poll-interval-ms:60000}", initialDelay = 15000)
    public void poll() {
        if ("polling".equalsIgnoreCase(triggerMode)) {
            alertService.recalculateNow();
        }
    }
}
