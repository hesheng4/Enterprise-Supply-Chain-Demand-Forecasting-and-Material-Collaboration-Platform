package com.sc.common.web.mq;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.sc.common.web.mq.entity.MqOutbox;
import com.sc.common.web.mq.mapper.MqOutboxMapper;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

@Component
public class OutboxRelayTask {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelayTask.class);

    @Autowired
    private MqOutboxMapper outboxMapper;
    @Autowired
    private RocketMQTemplate rocketMQTemplate;

    @Scheduled(fixedDelay = 2000, initialDelay = 4000)
    public void relay() {
        LocalDateTime now = LocalDateTime.now();
        List<MqOutbox> pending = outboxMapper.selectList(
                new LambdaQueryWrapper<MqOutbox>()
                        .and(q -> q.eq(MqOutbox::getStatus, "NEW")
                                .or(o -> o.eq(MqOutbox::getStatus, "FAIL").le(MqOutbox::getNextRetryAt, now)))
                        .orderByAsc(MqOutbox::getId)
                        .last("LIMIT 50"));
        for (MqOutbox row : pending) {
            try {
                rocketMQTemplate.syncSend(row.getRoutingKey(),
                        MessageBuilder.withPayload(row.getPayload().getBytes(StandardCharsets.UTF_8))
                                .setHeader("KEYS", row.getEventId())
                                .setHeader("bizVersion", String.valueOf(row.getBizVersion()))
                                .build(), 3000);
                MqOutbox upd = new MqOutbox();
                upd.setId(row.getId());
                upd.setStatus("SENT");
                upd.setSentAt(LocalDateTime.now());
                outboxMapper.updateById(upd);
            } catch (Exception e) {
                int retry = (row.getRetryCount() == null ? 0 : row.getRetryCount()) + 1;
                MqOutbox upd = new MqOutbox();
                upd.setId(row.getId());
                upd.setRetryCount(retry);
                upd.setStatus("NEW"); // 继续保持 NEW 允许下次自动补发，永不丢消息
                long backoffSec = Math.min(300L, (1L << Math.min(retry, 8)) * 2L);
                upd.setNextRetryAt(LocalDateTime.now().plusSeconds(backoffSec));
                outboxMapper.updateById(upd);
                log.warn("Outbox 投递暂未成功，已保留待重试 id={} routingKey={} retry={} err={}",
                        row.getId(), row.getRoutingKey(), retry, e.getMessage());
            }
        }
    }
}
