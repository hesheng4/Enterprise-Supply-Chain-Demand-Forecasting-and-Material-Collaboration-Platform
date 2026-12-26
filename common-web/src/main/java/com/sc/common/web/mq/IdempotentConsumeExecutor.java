package com.sc.common.web.mq;

import com.sc.common.web.mq.entity.MqConsumeLog;
import com.sc.common.web.mq.mapper.MqConsumeLogMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

@Component
public class IdempotentConsumeExecutor {
    @Autowired
    private MqConsumeLogMapper consumeLogMapper;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public IdempotentConsumeExecutor(PlatformTransactionManager txManager) {
        this.transactionTemplate = new TransactionTemplate(txManager);
    }

    /**
     * 在消费者自己的数据库本地事务内执行：先插幂等消费记录，再执行业务更新。
     * 使用编程式 TransactionTemplate 避免 Spring @Transactional 自调用代理失效问题。
     * 返回 true 表示本次真正执行了业务；false 表示重复消息已被幂等拦截。
     * businessWork 抛出异常时整个事务回滚（含 mq_consume_log 记录），异常继续抛出由 RocketMQ 重试。
     */
    public boolean execute(String eventId, String consumerGroup, Integer bizVersion, Runnable businessWork) {
        Boolean executed = transactionTemplate.execute(status -> {
            MqConsumeLog logRow = new MqConsumeLog();
            logRow.setEventId(eventId);
            logRow.setConsumerGroup(consumerGroup);
            logRow.setBizVersion(bizVersion == null ? 0 : bizVersion);
            logRow.setCreatedAt(LocalDateTime.now());
            try {
                consumeLogMapper.insert(logRow);
            } catch (DuplicateKeyException dup) {
                status.setRollbackOnly();
                return Boolean.FALSE;
            }
            businessWork.run();
            return Boolean.TRUE;
        });
        return Boolean.TRUE.equals(executed);
    }
}
