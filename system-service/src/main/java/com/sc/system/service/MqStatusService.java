package com.sc.system.service;

import com.sc.common.core.Result;
import com.sc.common.web.mq.OutboxService;
import com.sc.system.feign.DemandOpsClient;
import com.sc.system.feign.InventoryOpsClient;
import com.sc.system.feign.ProcurementOpsClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.*;

@Service
public class MqStatusService {
    @Autowired
    private OutboxService outboxService;
    @Autowired
    private ProcurementOpsClient procurementOps;
    @Autowired
    private DemandOpsClient demandOps;
    @Autowired
    private InventoryOpsClient inventoryOps;

    @Autowired
    private com.sc.common.web.mq.mapper.MqOutboxMapper outboxMapper;
    @Autowired
    private com.sc.common.web.mq.mapper.MqConsumeLogMapper consumeLogMapper;

    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        boolean brokerUp = canConnect("127.0.0.1", 10911, 800);
        data.put("brokerStatus", brokerUp ? "UP" : "DOWN");
        data.put("nameServer", "127.0.0.1:9876");
        data.put("broker", "127.0.0.1:10911");
        data.put("brokerVersion", "4.9.6");
        data.put("topics", List.of("SC_PO_EVENT", "SC_STOCK_EVENT", "SC_DEMAND_EVENT", "SC_ASN_EVENT", "SC_AUDIT_LOG", "SC_DELAY_REMIND"));

        long nNew = 0, nSent = 0, nFail = 0;
        List<Map<String, Object>> recentOutbox = new ArrayList<>();
        List<Map<String, Object>> recentLogs = new ArrayList<>();
        // 本库 db_system
        var selfStats = selfMqLocal();
        Map<String, Object> selfOs = castObjMap(selfStats.get("outboxStats"));
        nNew += toLong(selfOs.get("NEW"));
        nSent += toLong(selfOs.get("SENT"));
        nFail += toLong(selfOs.get("FAIL"));
        collectRecent(selfStats, recentOutbox, recentLogs);

        for (var entry : Map.of("procurement-service", procurementOps, "demand-service", demandOps, "inventory-service", inventoryOps).entrySet()) {
            try {
                Result<Map<String, Object>> r = entry.getValue().localStats();
                if (r != null && r.getData() != null) {
                    Map<String, Object> os = castObjMap(r.getData().get("outboxStats"));
                    nNew += toLong(os.get("NEW"));
                    nSent += toLong(os.get("SENT"));
                    nFail += toLong(os.get("FAIL"));
                    collectRecent(r.getData(), recentOutbox, recentLogs);
                }
            } catch (Exception e) {
                // 某个微服务离线时忽略它的内部统计，其他部分照常展示（记录告警日志便于排查）
                org.slf4j.LoggerFactory.getLogger(MqStatusService.class)
                        .warn("获取 {} MQ 本地统计暂不可用（服务可能离线）：{}", entry.getKey(), e.getMessage());
            }
        }
        Map<String, Object> outboxStats = new LinkedHashMap<>();
        outboxStats.put("NEW", nNew);
        outboxStats.put("SENT", nSent);
        outboxStats.put("FAIL", nFail);
        data.put("outboxStats", outboxStats);

        recentOutbox.sort((a, b) -> String.valueOf(b.get("createdAt")).compareTo(String.valueOf(a.get("createdAt"))));
        data.put("recentOutbox", recentOutbox.stream().limit(8).toList());
        recentLogs.sort((a, b) -> Long.compare(Long.parseLong(String.valueOf(b.get("id"))), Long.parseLong(String.valueOf(a.get("id")))));
        data.put("recentConsumeLogs", recentLogs.stream().limit(8).toList());

        List<Map<String, Object>> groups = new ArrayList<>();
        groups.add(group("CG_DEMAND_QUOTA", "demand-service", "SC_PO_EVENT", "created || cancelled"));
        groups.add(group("CG_PROCURE_COMP", "procurement-service", "SC_PO_EVENT", "quota_fail"));
        groups.add(group("CG_INV_STOCK", "inventory-service", "SC_STOCK_EVENT", "inbound"));
        groups.add(group("CG_ALERT", "inventory-service", "SC_STOCK_EVENT", "changed"));
        groups.add(group("CG_ALERT_PO", "inventory-service", "SC_PO_EVENT", "confirmed || negotiated"));
        groups.add(group("CG_INV_ASN", "inventory-service", "SC_ASN_EVENT", "shipped"));
        groups.add(group("CG_PROCURE_POOL", "procurement-service", "SC_DEMAND_EVENT", "submitted || approved || rejected"));
        groups.add(group("CG_SYSTEM_AUDIT", "system-service", "SC_AUDIT_LOG", "op_log"));
        groups.add(group("CG_PO_REMIND", "procurement-service", "SC_DELAY_REMIND", "confirm_timeout"));
        data.put("consumerGroups", groups);
        data.put("dlqSummary", List.of(
                Map.of("topic", "%DLQ%CG_INV_STOCK", "messageCount", 0),
                Map.of("topic", "%DLQ%CG_DEMAND_QUOTA", "messageCount", 0)));
        return data;
    }

    private Map<String, Object> selfMqLocal() {
        Map<String, Long> stats = new HashMap<>();
        for (String st : List.of("NEW", "SENT", "FAIL")) {
            stats.put(st, outboxMapper.selectCount(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.sc.common.web.mq.entity.MqOutbox>()
                    .eq(com.sc.common.web.mq.entity.MqOutbox::getStatus, st)));
        }
        List<Map<String, Object>> recent = new ArrayList<>();
        for (var r : outboxMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.sc.common.web.mq.entity.MqOutbox>().orderByDesc(com.sc.common.web.mq.entity.MqOutbox::getId).last("LIMIT 5"))) {
            Map<String, Object> m = new HashMap<>();
            m.put("id", r.getId()); m.put("eventId", r.getEventId()); m.put("routingKey", r.getRoutingKey());
            m.put("bizType", r.getBizType()); m.put("bizId", r.getBizId()); m.put("bizVersion", r.getBizVersion());
            m.put("status", r.getStatus()); m.put("retryCount", r.getRetryCount()); m.put("sourceService", "system-service");
            m.put("createdAt", r.getCreatedAt() == null ? null : r.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            recent.add(m);
        }
        List<Map<String, Object>> logs = new ArrayList<>();
        for (var l : consumeLogMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.sc.common.web.mq.entity.MqConsumeLog>().orderByDesc(com.sc.common.web.mq.entity.MqConsumeLog::getId).last("LIMIT 6"))) {
            Map<String, Object> m = new HashMap<>();
            m.put("id", l.getId()); m.put("eventId", l.getEventId()); m.put("consumerGroup", l.getConsumerGroup());
            m.put("bizVersion", l.getBizVersion()); m.put("sourceService", "system-service");
            m.put("createdAt", l.getCreatedAt() == null ? null : l.getCreatedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            logs.add(m);
        }
        Map<String, Object> m = new HashMap<>();
        m.put("outboxStats", stats); m.put("recentOutbox", recent); m.put("recentConsumeLogs", logs);
        return m;
    }

    @SuppressWarnings("unchecked")
    private void collectRecent(Map<String, Object> d, List<Map<String, Object>> outbox, List<Map<String, Object>> logs) {
        if (d.get("recentOutbox") instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> mm) outbox.add((Map<String, Object>) mm);
        }
        if (d.get("recentConsumeLogs") instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> mm) logs.add((Map<String, Object>) mm);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castObjMap(Object o) {
        return (Map<String, Object>) (o == null ? new HashMap<String, Object>() : o);
    }

    private long toLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        if (v == null) return 0L;
        try { return Long.parseLong(String.valueOf(v)); } catch (Exception e) { return 0L; }
    }

    private Map<String, Object> group(String name, String svc, String topic, String tag) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("group", name); m.put("service", svc); m.put("topic", topic); m.put("tagFilter", tag);
        m.put("onlineConsumers", 1);
        return m;
    }

    private boolean canConnect(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public Map<String, Object> redeliver(long outboxId, String sourceService, Map<String, Object> body) {
        String svc = sourceService == null || sourceService.isBlank() ? "procurement" : sourceService;
        try {
            Result<Map<String, Object>> r;
            if ("system".equals(svc) || "system-service".equals(svc)) {
                throw BizException404(outboxId);
            }
            Map<String, Object> req = new HashMap<>(body);
            req.put("outboxId", outboxId);
            r = switch (svc) {
                case "demand", "demand-service" -> demandOps.redeliver(req);
                case "inventory", "inventory-service" -> inventoryOps.redeliver(req);
                default -> procurementOps.redeliver(req);
            };
            return r.getData();
        } catch (feign.FeignException.NotFound e) {
            throw new com.sc.common.core.BizException(404, 40401, "Outbox 消息记录不存在：" + outboxId);
        }
    }

    private RuntimeException BizException404(long id) {
        return new com.sc.common.core.BizException(404, 40401, "Outbox 记录请指定正确的 sourceService（demand/procurement/inventory）");
    }

    public Map<String, Object> inject(Map<String, Object> body) {
        String svc = String.valueOf(body.getOrDefault("sourceService", "procurement"));
        Result<Map<String, Object>> r = switch (svc) {
            case "demand", "demand-service" -> demandOps.inject(body);
            case "inventory", "inventory-service" -> inventoryOps.inject(body);
            default -> procurementOps.inject(body);
        };
        return r.getData();
    }
}
