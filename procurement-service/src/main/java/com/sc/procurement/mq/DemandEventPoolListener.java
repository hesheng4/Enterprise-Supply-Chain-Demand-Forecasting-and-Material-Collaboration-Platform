package com.sc.procurement.mq;

import com.sc.common.web.mq.IdempotentConsumeExecutor;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RocketMQMessageListener(topic = "SC_DEMAND_EVENT", consumerGroup = "CG_PROCURE_POOL",
        selectorExpression = "submitted || approved || rejected", maxReconsumeTimes = 3)
public class DemandEventPoolListener implements RocketMQListener<MessageExt> {
    private static final Logger log = LoggerFactory.getLogger(DemandEventPoolListener.class);
    public static final Map<String, Object> POOL_PROJECTION = new ConcurrentHashMap<>();

    @Autowired
    private IdempotentConsumeExecutor idempotent;

    @Override
    public void onMessage(MessageExt msg) {
        String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
        String tag = msg.getTags() == null ? "" : msg.getTags();
        int ver = 0;
        try {
            String b = new String(msg.getBody(), StandardCharsets.UTF_8);
            Map<?, ?> m = new com.fasterxml.jackson.databind.ObjectMapper().readValue(b, Map.class);
            if (m.get("bizVersion") != null) ver = Integer.parseInt(String.valueOf(m.get("bizVersion")));
        } catch (Exception ignored) {}
        final int v = ver;
        idempotent.execute(eventId, "CG_PROCURE_POOL", v, () -> {
            // 本地轻量待办投影缓存：记录最近刷新时间与标签（采购申请池列表实时从 demand-service 查询）
            POOL_PROJECTION.put("lastTag", tag);
            POOL_PROJECTION.put("lastEventAt", System.currentTimeMillis());
            POOL_PROJECTION.put("lastBizVersion", v);
            log.info("CG_PROCURE_POOL 消费 {} 事件，已刷新采购待下单池投影标记", tag);
        });
    }
}
