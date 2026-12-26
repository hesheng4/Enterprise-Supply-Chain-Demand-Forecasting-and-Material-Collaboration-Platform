package com.sc.demand.mq;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.web.mq.IdempotentConsumeExecutor;
import com.sc.common.web.mq.OutboxService;
import com.sc.demand.entity.DemandApply;
import com.sc.demand.entity.DemandItem;
import com.sc.demand.mapper.DemandApplyMapper;
import com.sc.demand.mapper.DemandItemMapper;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;

@Component
@RocketMQMessageListener(topic = "SC_PO_EVENT", consumerGroup = "CG_DEMAND_QUOTA",
        selectorExpression = "created || cancelled", maxReconsumeTimes = 3)
public class PoQuotaListener implements RocketMQListener<MessageExt> {
    private static final Logger log = LoggerFactory.getLogger(PoQuotaListener.class);
    private static final String GROUP = "CG_DEMAND_QUOTA";

    @Autowired
    private IdempotentConsumeExecutor idempotent;
    @Autowired
    private DemandItemMapper itemMapper;
    @Autowired
    private DemandApplyMapper applyMapper;
    @Autowired
    private OutboxService outboxService;
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public void onMessage(MessageExt msg) {
        String eventId = msg.getKeys() != null ? msg.getKeys() : msg.getMsgId();
        String tag = msg.getTags() != null ? msg.getTags() : "created";
        int bizVersion = 0;
        String body = new String(msg.getBody(), StandardCharsets.UTF_8);
        Map<String, Object> payload;
        try {
            payload = mapper.readValue(body, new TypeReference<Map<String, Object>>() {});
            if (payload.get("bizVersion") != null) bizVersion = Integer.parseInt(String.valueOf(payload.get("bizVersion")));
        } catch (Exception e) {
            log.error("PO 额度事件反序列化失败，直接丢弃不重试：{}", body);
            return;
        }
        final int version = bizVersion;
        boolean release = "cancelled".equals(tag) || "RELEASE".equalsIgnoreCase(String.valueOf(payload.get("direction")));

        try {
            Boolean executed = idempotent.execute(eventId, GROUP, version, () -> {
                List<Map<String, Object>> changes = extractChanges(payload);
                Set<Long> applyIds = new HashSet<>();
                for (Map<String, Object> c : changes) {
                    Long diId = Long.valueOf(String.valueOf(c.get("demandItemId")));
                    BigDecimal delta = new BigDecimal(String.valueOf(c.get("deltaQty")));
                    DemandItem di = itemMapper.selectById(diId);
                    if (di == null) continue;
                    applyIds.add(di.getApplyId());
                    if (!release) {
                        int rows = itemMapper.occupyQuota(diId, delta);
                        if (rows == 0) throw new QuotaLackSignal("申请明细 #" + diId + " 剩余下单额度不足（并发抢量）");
                    } else {
                        itemMapper.releaseQuota(diId, delta);
                    }
                }
                for (Long applyId : applyIds) {
                    List<DemandItem> all = itemMapper.selectList(new LambdaQueryWrapper<DemandItem>().eq(DemandItem::getApplyId, applyId));
                    DemandApply a = applyMapper.selectById(applyId);
                    if (a == null || all.isEmpty()) continue;
                    boolean allDone = all.stream().allMatch(x -> x.getOrderedQty().compareTo(x.getQuantity()) >= 0);
                    if (!release && allDone && "APPROVED".equals(a.getStatus())) {
                        applyMapper.update(null, new LambdaUpdateWrapper<DemandApply>()
                                .eq(DemandApply::getId, applyId)
                                .set(DemandApply::getStatus, "ORDERED")
                                .set(DemandApply::getVersion, a.getVersion() + 1)
                                .set(DemandApply::getUpdatedAt, LocalDateTime.now()));
                    } else if (release && !allDone && "ORDERED".equals(a.getStatus())) {
                        applyMapper.update(null, new LambdaUpdateWrapper<DemandApply>()
                                .eq(DemandApply::getId, applyId)
                                .set(DemandApply::getStatus, "APPROVED")
                                .set(DemandApply::getVersion, a.getVersion() + 1)
                                .set(DemandApply::getUpdatedAt, LocalDateTime.now()));
                    }
                }
            });
            if (!executed) log.info("幂等拦截重复核销消息 eventId={}", eventId);
        } catch (QuotaLackSignal lack) {
            // 关键设计：额度不足是客观事实，绝不抛给 RocketMQ 无限重试！本地事务已整体回滚，转而在事务外发反向补偿消息 quota_fail。
            Long poId = payload.get("poId") != null ? Long.valueOf(String.valueOf(payload.get("poId"))) : msg.getMsgId().hashCode() & 0xFFFFFFFFL;
            Map<String, Object> comp = new HashMap<>();
            comp.put("poId", poId);
            comp.put("bizId", poId);
            comp.put("reason", "并发抢量补偿（quota_fail）：" + lack.getMessage() + "，系统自动取消未确认订单");
            comp.put("eventRef", eventId);
            try {
                outboxService.sendNow("SC_PO_EVENT:quota_fail", null, 0, comp);
                log.warn("额度不足已发送 SC_PO_EVENT:quota_fail 补偿消息，poId={} eventId={}", poId, eventId);
            } catch (Exception sendEx) {
                // 连补偿消息都发不出去（Broker 刚宕机）：写入本库 mq_outbox 让 Relay 稍后补发
                outboxService.write("SC_PO_EVENT:quota_fail", "PO", poId, version, comp);
                log.error("quota_fail 直发失败，已写入本库 mq_outbox 待 Relay 补发：{}", sendEx.getMessage());
            }
        } catch (Exception e) {
            // 真正的技术异常（数据库连接断开、死锁等）抛出由 RocketMQ 重试
            throw new RuntimeException("申请额度核销失败，触发 RocketMQ 重试：" + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractChanges(Map<String, Object> payload) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (payload.get("quotaChanges") instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> m) {
                Map<String, Object> row = new HashMap<>();
                for (var en : m.entrySet()) row.put(String.valueOf(en.getKey()), en.getValue());
                out.add(row);
            }
        }
        if (out.isEmpty() && payload.get("items") instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> m) {
                Object diId = m.get("demandItemId");
                if (diId != null) {
                    Map<String, Object> row = new HashMap<>();
                    row.put("demandItemId", Long.valueOf(String.valueOf(diId)));
                    row.put("deltaQty", new BigDecimal(String.valueOf(m.get("quantity"))));
                    out.add(row);
                }
            }
        }
        return out;
    }

    static class QuotaLackSignal extends RuntimeException {
        QuotaLackSignal(String msg) { super(msg); }
    }
}
