package com.sc.system.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.mq.IdempotentConsumeExecutor;
import com.sc.system.entity.OperationLog;
import com.sc.system.mapper.OperationLogMapper;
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

@Component
@RocketMQMessageListener(topic = "SC_AUDIT_LOG", consumerGroup = "CG_SYSTEM_AUDIT",
        selectorExpression = "op_log", maxReconsumeTimes = 3)
public class AuditLogListener implements RocketMQListener<MessageExt> {
    private static final Logger log = LoggerFactory.getLogger(AuditLogListener.class);
    @Autowired
    private OperationLogMapper operationLogMapper;
    @Autowired
    private IdempotentConsumeExecutor idempotent;

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public void onMessage(MessageExt msg) {
        String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
        String body = new String(msg.getBody(), StandardCharsets.UTF_8);
        try {
            Map<?, ?> m = mapper.readValue(body, Map.class);
            idempotent.execute(eventId, "CG_SYSTEM_AUDIT", 0, () -> {
                OperationLog row = new OperationLog();
                Object uid = m.get("userId");
                row.setUserId(uid == null ? null : Long.valueOf(String.valueOf(uid)));
                row.setUserName(str(m.get("userName"), "系统"));
                row.setRole(str(m.get("role"), "SYSTEM"));
                String action = str(m.get("action"), "业务操作");
                row.setAction(action.length() > 60 ? action.substring(0, 60) : action);
                String detail = m.get("detail") == null ? null : String.valueOf(m.get("detail"));
                row.setDetail(detail != null && detail.length() > 490 ? detail.substring(0, 490) : detail);
                Object trace = m.get("traceId");
                row.setTraceId(trace == null ? null : String.valueOf(trace));
                Object ip = m.get("ip");
                row.setIp(ip == null ? "127.0.0.1" : String.valueOf(ip));
                row.setCreatedAt(LocalDateTime.now());
                operationLogMapper.insert(row);
            });
        } catch (Exception e) {
            if (e instanceof com.sc.common.core.BizException be) throw be;
            log.error("消费审计日志失败 eventId={} body={}", eventId, body, e);
            throw new RuntimeException("审计日志落库失败，触发 RocketMQ 重试", e);
        }
    }

    private String str(Object o, String def) { return o == null ? def : String.valueOf(o); }
}
