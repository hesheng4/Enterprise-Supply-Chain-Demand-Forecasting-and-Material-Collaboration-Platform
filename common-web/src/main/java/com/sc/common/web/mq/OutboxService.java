package com.sc.common.web.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.mq.entity.MqOutbox;
import com.sc.common.web.mq.mapper.MqOutboxMapper;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class OutboxService {
    @Autowired
    private MqOutboxMapper outboxMapper;
    @Autowired
    private RocketMQTemplate rocketMQTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 必须在业务本地 @Transactional 方法内调用：业务表与 mq_outbox 同库同事务写入 */
    public String write(String topicAndTag, String bizType, Long bizId, Integer bizVersion, Object payload) {
        String eventId = UUID.randomUUID().toString().replace("-", "");
        MqOutbox row = new MqOutbox();
        row.setEventId(eventId);
        row.setRoutingKey(topicAndTag);
        row.setBizType(bizType);
        row.setBizId(bizId == null ? 0L : bizId);
        row.setBizVersion(bizVersion == null ? 0 : bizVersion);
        try {
            row.setPayload(objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("消息序列化失败", e);
        }
        row.setStatus("NEW");
        row.setRetryCount(0);
        row.setCreatedAt(LocalDateTime.now());
        outboxMapper.insert(row);
        return eventId;
    }

    /** 直接投递 RocketMQ（用于延迟消息、演示注入、死信重投等非 Outbox 场景） */
    public void sendNow(String topicAndTag, String eventId, int delayLevel, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            String finalEventId = (eventId == null) ? UUID.randomUUID().toString().replace("-", "") : eventId;
            var builder = MessageBuilder.withPayload(json.getBytes(StandardCharsets.UTF_8))
                    .setHeader("KEYS", finalEventId);
            if (delayLevel > 0) {
                rocketMQTemplate.syncSend(topicAndTag, builder.build(), 5000, delayLevel);
            } else {
                rocketMQTemplate.syncSend(topicAndTag, builder.build(), 5000);
            }
        } catch (Exception e) {
            throw new IllegalStateException("RocketMQ 发送失败：" + e.getMessage(), e);
        }
    }
}
