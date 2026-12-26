package com.sc.inventory.mq;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.mq.IdempotentConsumeExecutor;
import com.sc.inventory.service.AlertService;
import com.sc.inventory.service.InventoryService;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
@RocketMQMessageListener(topic = "SC_STOCK_EVENT", consumerGroup = "CG_INV_STOCK",
        selectorExpression = "inbound", maxReconsumeTimes = 3)
public class StockInboundListener implements RocketMQListener<MessageExt> {
    private static final Logger log = LoggerFactory.getLogger(StockInboundListener.class);
    private static final String GROUP = "CG_INV_STOCK";

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private AlertService alertService;
    @Autowired
    private IdempotentConsumeExecutor idempotent;
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public void onMessage(MessageExt msg) {
        String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
        int bizVersion = 0;
        String body = new String(msg.getBody(), StandardCharsets.UTF_8);
        Map<String, Object> payload;
        try {
            payload = mapper.readValue(body, new TypeReference<Map<String, Object>>() {});
            if (payload.get("bizVersion") != null) bizVersion = Integer.parseInt(String.valueOf(payload.get("bizVersion")));
        } catch (Exception e) {
            log.error("入库消息格式错误丢弃：{}", body);
            return;
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = payload.get("items") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        String asnNo = payload.get("asnNo") == null ? String.valueOf(payload.getOrDefault("receiptNo", "ASN")) : String.valueOf(payload.get("asnNo"));
        final int ver = bizVersion;

        List<Long> matIds = new ArrayList<>();
        for (Map<String, Object> it : items) {
            if (it.get("materialId") != null) matIds.add(Long.valueOf(String.valueOf(it.get("materialId"))));
        }
        try {
            Boolean executed = idempotent.execute(eventId, GROUP, ver, () -> {
                String summary = inventoryService.applyInboundTx(items, asnNo);
                log.info("CG_INV_STOCK 异步入库完成 eventId={} -> {}", eventId, summary);
                if (!matIds.isEmpty()) alertService.recalcForMaterialsTx(matIds);
            });
            if (!executed) log.info("CG_INV_STOCK 幂等拦截重复入库消息 eventId={}（库存未二次增加）", eventId);
        } catch (Exception e) {
            throw new RuntimeException("异步入库失败触发 RocketMQ 重试：" + e.getMessage(), e);
        }
    }
}
