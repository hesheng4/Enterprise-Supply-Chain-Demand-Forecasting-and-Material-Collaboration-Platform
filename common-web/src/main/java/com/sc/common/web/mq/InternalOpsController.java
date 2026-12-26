package com.sc.common.web.mq;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.core.BizException;
import com.sc.common.core.Result;
import com.sc.common.web.mq.entity.MqConsumeLog;
import com.sc.common.web.mq.entity.MqOutbox;
import com.sc.common.web.mq.mapper.MqConsumeLogMapper;
import com.sc.common.web.mq.mapper.MqOutboxMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

/** 供 system-service 通过内部 Feign 汇总 4 个业务库 mq_outbox / mq_consume_log 状态的内部接口（网关对外拦截 /internal/**） */
@RestController
public class InternalOpsController {
    @Autowired
    private MqOutboxMapper outboxMapper;
    @Autowired
    private MqConsumeLogMapper consumeLogMapper;
    @Autowired
    private OutboxService outboxService;
    @Value("${spring.application.name}")
    private String serviceName;
    private final ObjectMapper mapper = new ObjectMapper();

    @GetMapping("/internal/mq/local-stats")
    public Result<Map<String, Object>> localStats() {
        Map<String, Long> stats = new LinkedHashMap<>();
        stats.put("NEW", outboxMapper.selectCount(new LambdaQueryWrapper<MqOutbox>().eq(MqOutbox::getStatus, "NEW")));
        stats.put("SENT", outboxMapper.selectCount(new LambdaQueryWrapper<MqOutbox>().eq(MqOutbox::getStatus, "SENT")));
        stats.put("FAIL", outboxMapper.selectCount(new LambdaQueryWrapper<MqOutbox>().eq(MqOutbox::getStatus, "FAIL")));
        List<MqOutbox> recent = outboxMapper.selectList(new LambdaQueryWrapper<MqOutbox>().orderByDesc(MqOutbox::getId).last("LIMIT 5"));
        List<Map<String, Object>> recentList = new ArrayList<>();
        for (MqOutbox r : recent) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("eventId", r.getEventId());
            m.put("routingKey", r.getRoutingKey());
            m.put("bizType", r.getBizType());
            m.put("bizId", r.getBizId());
            m.put("bizVersion", r.getBizVersion());
            m.put("status", r.getStatus());
            m.put("retryCount", r.getRetryCount());
            m.put("createdAt", r.getCreatedAt() == null ? null : r.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            m.put("sourceService", serviceName);
            recentList.add(m);
        }
        List<MqConsumeLog> logs = consumeLogMapper.selectList(new LambdaQueryWrapper<MqConsumeLog>().orderByDesc(MqConsumeLog::getId).last("LIMIT 6"));
        List<Map<String, Object>> logList = new ArrayList<>();
        for (MqConsumeLog l : logs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("eventId", l.getEventId());
            m.put("consumerGroup", l.getConsumerGroup());
            m.put("bizVersion", l.getBizVersion());
            m.put("createdAt", l.getCreatedAt() == null ? null : l.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            m.put("sourceService", serviceName);
            logList.add(m);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("outboxStats", stats);
        data.put("recentOutbox", recentList);
        data.put("recentConsumeLogs", logList);
        return Result.ok(data);
    }

    @PostMapping("/internal/mq/redeliver")
    public Result<Map<String, Object>> redeliver(@RequestBody Map<String, Object> body) {
        Long outboxId = Long.valueOf(String.valueOf(body.get("outboxId")));
        MqOutbox row = outboxMapper.selectById(outboxId);
        if (row == null) throw BizException.notFound("Outbox 消息记录不存在：" + outboxId);
        try {
            outboxService.sendNow(row.getRoutingKey(), row.getEventId(), 0, mapper.readValue(row.getPayload(), new TypeReference<Map<String, Object>>() {}));
            MqOutbox upd = new MqOutbox();
            upd.setId(row.getId());
            upd.setStatus("SENT");
            upd.setSentAt(LocalDateTime.now());
            outboxMapper.updateById(upd);
            Map<String, Object> d = new HashMap<>();
            d.put("outboxId", outboxId);
            d.put("sourceService", serviceName);
            d.put("routingKey", row.getRoutingKey());
            d.put("status", "SENT");
            return Result.ok("已触发 RocketMQ 补偿投递", d);
        } catch (Exception e) {
            throw new BizException(503, 50301, "RocketMQ 当前不可用，重投未成功：" + e.getMessage());
        }
    }

    @PostMapping("/internal/mq/inject")
    @SuppressWarnings("unchecked")
    public Result<Map<String, Object>> inject(@RequestBody Map<String, Object> body) {
        String mode = String.valueOf(body.getOrDefault("mode", "DUPLICATE"));
        Long outboxId = Long.valueOf(String.valueOf(body.get("sourceOutboxId")));
        MqOutbox row = outboxMapper.selectById(outboxId);
        if (row == null) throw BizException.notFound("参考的 Outbox 记录不存在：" + outboxId);
        try {
            Map<String, Object> payload = mapper.readValue(row.getPayload(), new TypeReference<Map<String, Object>>() {});
            Map<String, Object> d = new HashMap<>();
            d.put("mode", mode);
            d.put("topic", row.getRoutingKey().split(":")[0]);
            d.put("tag", row.getRoutingKey().contains(":") ? row.getRoutingKey().split(":")[1] : "");
            if ("DUPLICATE".equals(mode)) {
                // 沿用同一个 eventId（消息键 KEYS）发送两次，验证消费幂等
                outboxService.sendNow(row.getRoutingKey(), row.getEventId(), 0, payload);
                outboxService.sendNow(row.getRoutingKey(), row.getEventId(), 0, payload);
                d.put("keys", row.getEventId());
                d.put("sentCount", 2);
                d.put("expectedResult", "业务只执行一次，第二条因 (event_id, consumer_group) 唯一索引冲突被拦截并 ACK");
            } else {
                String tag = row.getRoutingKey().contains(":") ? row.getRoutingKey().split(":")[1] : "";
                if (!"inbound".equals(tag) && !"changed".equals(tag)) {
                    throw BizException.badRequest("乱序/迟到重放注入演示请选择库存入库（inbound）或库存变动（changed）类 Outbox 记录，以演示业务幂等键 idempotency_key 的第二层防护");
                }
                Object bvObj = payload.get("bizVersion");
                int bv = bvObj == null ? row.getBizVersion() : Integer.parseInt(String.valueOf(bvObj));
                int stale = Math.max(0, bv - 2);
                payload.put("bizVersion", stale);
                payload.put("injectNote", "模拟乱序/迟到旧版本消息重放（新 eventId + 旧 bizVersion，但携带原业务 idempotencyKey）");
                outboxService.sendNow(row.getRoutingKey(), null, 0, payload);
                d.put("bizVersion", stale);
                d.put("sentCount", 1);
                d.put("expectedResult", "虽为新 eventId（绕过消息级幂等日志），但入库明细携带原业务幂等键 idempotencyKey，被 stock_txn 唯一索引拦截，库存绝不重复增加");
            }
            return Result.ok("已注入 RocketMQ 测试消息", d);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(503, 50301, "注入消息发送失败（RocketMQ 不可用）：" + e.getMessage());
        }
    }
}
