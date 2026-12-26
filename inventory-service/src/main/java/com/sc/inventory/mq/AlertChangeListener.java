package com.sc.inventory.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.mq.IdempotentConsumeExecutor;
import com.sc.inventory.service.AlertService;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@Component
@RocketMQMessageListener(topic = "SC_STOCK_EVENT", consumerGroup = "CG_ALERT",
        selectorExpression = "changed", maxReconsumeTimes = 3)
public class AlertChangeListener implements RocketMQListener<MessageExt> {
    @Autowired
    private AlertService alertService;
    @Autowired
    private IdempotentConsumeExecutor idempotent;
    @Value("${alert.trigger-mode:mq}")
    private String triggerMode;

    @Override
    public void onMessage(MessageExt msg) {
        String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
        try {
            Map<?, ?> m = new ObjectMapper().readValue(new String(msg.getBody(), StandardCharsets.UTF_8), Map.class);
            Object midObj = m.get("materialId") != null ? m.get("materialId") : m.get("matId");
            List<Long> ids = new java.util.ArrayList<>();
            if (midObj != null) ids.add(Long.valueOf(String.valueOf(midObj)));
            idempotent.execute(eventId, "CG_ALERT", 0, () -> {
                if ("mq".equalsIgnoreCase(triggerMode) && !ids.isEmpty()) {
                    alertService.recalcForMaterialsTx(ids);
                }
            });
        } catch (Exception e) {
            throw new RuntimeException("预警事件重算失败：" + e.getMessage(), e);
        }
    }
}
