package com.sc.procurement.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.mq.IdempotentConsumeExecutor;
import com.sc.procurement.entity.PurchaseOrder;
import com.sc.procurement.mapper.PurchaseOrderMapper;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@RocketMQMessageListener(topic = "SC_PO_EVENT", consumerGroup = "CG_PROCURE_COMP",
        selectorExpression = "quota_fail", maxReconsumeTimes = 3)
public class QuotaFailCompListener implements RocketMQListener<MessageExt> {
    private static final Logger log = LoggerFactory.getLogger(QuotaFailCompListener.class);
    @Autowired
    private PurchaseOrderMapper poMapper;
    @Autowired
    private IdempotentConsumeExecutor idempotent;
    @Autowired
    private AuditLogSender auditLogSender;
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public void onMessage(MessageExt msg) {
        String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
        String body = new String(msg.getBody(), StandardCharsets.UTF_8);
        try {
            Map<?, ?> m = mapper.readValue(body, Map.class);
            Object pObj = m.get("poId") != null ? m.get("poId") : m.get("bizId");
            if (pObj == null) { log.warn("quota_fail 缺少 poId，忽略：{}", body); return; }
            Long poId = Long.valueOf(String.valueOf(pObj));
            String reason = m.get("reason") != null ? String.valueOf(m.get("reason")) : "并发超额度补偿（quota_fail）";
            AtomicBoolean cancelled = new AtomicBoolean(false);
            AtomicBoolean needManual = new AtomicBoolean(false);
            idempotent.execute(eventId, "CG_PROCURE_COMP", 0, () -> {
                PurchaseOrder po = poMapper.selectForUpdate(poId);
                if (po == null) return;
                if ("PENDING_CONFIRM".equals(po.getStatus())) {
                    po.setStatus("CANCELLED");
                    po.setCancelReason(reason.length() > 240 ? reason.substring(0, 240) : reason);
                    po.setVersion(po.getVersion() + 1);
                    po.setUpdatedAt(LocalDateTime.now());
                    poMapper.updateById(po);
                    cancelled.set(true);
                } else if (!"CANCELLED".equals(po.getStatus())) {
                    needManual.set(true);
                }
            });
            if (cancelled.get()) {
                auditLogSender.send("并发超额度补偿取消订单", "订单 #" + poId + " 已因额度不足自动取消：" + reason);
                log.warn("已自动补偿取消超额订单 poId={}", poId);
            } else if (needManual.get()) {
                auditLogSender.send("超额订单需人工核查告警", "订单 #" + poId + " 已非待确认状态，不强取消，请人工核查");
            }
        } catch (Exception e) {
            throw new RuntimeException("处理 quota_fail 补偿消息失败，触发重试", e);
        }
    }
}
