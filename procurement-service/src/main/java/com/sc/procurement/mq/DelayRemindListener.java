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
import java.util.Map;

@Component
@RocketMQMessageListener(topic = "SC_DELAY_REMIND", consumerGroup = "CG_PO_REMIND",
        selectorExpression = "confirm_timeout", maxReconsumeTimes = 3)
public class DelayRemindListener implements RocketMQListener<MessageExt> {
    private static final Logger log = LoggerFactory.getLogger(DelayRemindListener.class);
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
        try {
            Map<?, ?> m = mapper.readValue(new String(msg.getBody(), StandardCharsets.UTF_8), Map.class);
            if (m.get("poId") == null) return;
            Long poId = Long.valueOf(String.valueOf(m.get("poId")));
            Boolean executed = idempotent.execute(eventId, "CG_PO_REMIND", 0, () -> {
                PurchaseOrder po = poMapper.selectById(poId);
                if (po != null && "PENDING_CONFIRM".equals(po.getStatus())) {
                    // 触发自动催办操作记录（直接插操作日志由 system 消费）
                }
            });
            if (executed) {
                PurchaseOrder po = poMapper.selectById(poId);
                if (po != null && "PENDING_CONFIRM".equals(po.getStatus())) {
                    auditLogSender.send("S02超时未确认自动催办", "订单 " + po.getPoNo() + " 延迟消息到期仍处于待确认状态，系统自动催办供应商确认（RocketMQ 延迟级别消息生效）");
                    log.info("S02 延迟催办触发：订单 {} 仍待确认，已发送催办记录", po.getPoNo());
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("处理延迟催办消息失败", e);
        }
    }
}
