package com.sc.inventory.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.mq.IdempotentConsumeExecutor;
import com.sc.inventory.service.AlertService;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class SupplyEventAlertListeners {
    @Component
    @RocketMQMessageListener(topic = "SC_PO_EVENT", consumerGroup = "CG_ALERT_PO",
            selectorExpression = "confirmed || negotiated", maxReconsumeTimes = 3)
    public static class PoAlertListener implements RocketMQListener<MessageExt> {
        @Autowired private AlertService alertService;
        @Autowired private IdempotentConsumeExecutor idempotent;

        @Override
        public void onMessage(MessageExt msg) {
            String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
            try {
                Map<?, ?> m = new ObjectMapper().readValue(new String(msg.getBody(), StandardCharsets.UTF_8), Map.class);
                List<Long> ids = new ArrayList<>();
                if (m.get("materialIds") instanceof List<?> l) {
                    for (Object o : l) ids.add(Long.valueOf(String.valueOf(o)));
                }
                idempotent.execute(eventId, "CG_ALERT_PO", 0, () -> {
                    if (!ids.isEmpty()) alertService.recalcForMaterialsTx(ids);
                });
            } catch (Exception e) {
                throw new RuntimeException("订单在途预警重算失败", e);
            }
        }
    }

    @Component
    @RocketMQMessageListener(topic = "SC_ASN_EVENT", consumerGroup = "CG_INV_ASN",
            selectorExpression = "shipped", maxReconsumeTimes = 3)
    public static class AsnAlertListener implements RocketMQListener<MessageExt> {
        @Autowired private AlertService alertService;
        @Autowired private IdempotentConsumeExecutor idempotent;

        @Override
        public void onMessage(MessageExt msg) {
            String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
            try {
                Map<?, ?> m = new ObjectMapper().readValue(new String(msg.getBody(), StandardCharsets.UTF_8), Map.class);
                List<Long> ids = new ArrayList<>();
                if (m.get("materialIds") instanceof List<?> l) {
                    for (Object o : l) ids.add(Long.valueOf(String.valueOf(o)));
                }
                idempotent.execute(eventId, "CG_INV_ASN", 0, () -> {
                    if (!ids.isEmpty()) alertService.recalcForMaterialsTx(ids);
                });
            } catch (Exception e) {
                throw new RuntimeException("ASN 在途预警重算失败", e);
            }
        }
    }
}
