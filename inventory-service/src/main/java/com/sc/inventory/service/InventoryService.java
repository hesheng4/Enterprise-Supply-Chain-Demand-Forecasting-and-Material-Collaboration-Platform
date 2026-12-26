package com.sc.inventory.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sc.common.core.BizException;
import com.sc.common.core.UserContext;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.mq.OutboxService;
import com.sc.common.web.util.PageUtils;
import com.sc.inventory.entity.StockBalance;
import com.sc.inventory.entity.StockTxn;
import com.sc.inventory.feign.SystemClient;
import com.sc.inventory.mapper.StockBalanceMapper;
import com.sc.inventory.mapper.StockTxnMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class InventoryService {
    @Autowired
    private StockBalanceMapper balanceMapper;
    @Autowired
    private StockTxnMapper txnMapper;
    @Autowired
    private OutboxService outboxService;
    @Autowired
    private SystemClient systemClient;
    @Autowired
    private AuditLogSender auditLogSender;

    @Value("${alert.trigger-mode:mq}")
    private String alertTriggerMode;

    @Transactional
    public Map<String, Object> issueStock(Map<String, Object> body) {
        Long materialId = body.get("materialId") == null ? null : Long.valueOf(String.valueOf(body.get("materialId")));
        BigDecimal qty = body.get("quantity") == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(body.get("quantity")));
        String reason = body.get("reason") == null ? "" : String.valueOf(body.get("reason")).trim();
        String requestId = body.get("requestId") == null ? "" : String.valueOf(body.get("requestId")).trim();
        if (materialId == null) throw BizException.badRequest("materialId 不能为空");
        if (qty.compareTo(BigDecimal.ZERO) <= 0) throw BizException.badRequest("出库数量必须大于 0");
        if (reason.isBlank()) throw BizException.badRequest("领料用途 reason 不能为空");
        if (requestId.isBlank()) throw BizException.badRequest("幂等请求号 requestId 不能为空");

        String idemKey = "ISS_" + requestId;
        Long dup = txnMapper.selectCount(new LambdaQueryWrapper<StockTxn>().eq(StockTxn::getIdempotencyKey, idemKey));
        if (dup != null && dup > 0) throw new BizException(409, 40903, "幂等拦截：该出库请求已提交过，未重复扣减库存");

        ensureBalanceRow(materialId);
        int updated = balanceMapper.deductStock(materialId, qty);
        if (updated == 0) {
            StockBalance cur = balanceMapper.selectOne(new LambdaQueryWrapper<StockBalance>().eq(StockBalance::getMaterialId, materialId));
            BigDecimal curOnHand = cur == null ? BigDecimal.ZERO : cur.getOnHandQty();
            throw new BizException(409, 40910, "库存不足拦截：当前可用库存仅 " + curOnHand.setScale(2, RoundingMode.HALF_UP)
                    + "，无法出库 " + qty.stripTrailingZeros().toPlainString() + "，库存不会被扣成负数");
        }
        StockBalance after = balanceMapper.selectOne(new LambdaQueryWrapper<StockBalance>().eq(StockBalance::getMaterialId, materialId));
        String txnNo = "TX" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"));

        StockTxn tx = new StockTxn();
        tx.setTxnNo(txnNo); tx.setIdempotencyKey(idemKey);
        tx.setMaterialId(materialId); tx.setChangeType("OUT"); tx.setQuantity(qty);
        tx.setAfterQty(after.getOnHandQty()); tx.setBizType("ISSUE_OUT");
        tx.setBizNo("LL" + String.format("%06d", System.currentTimeMillis() % 1000000L));
        tx.setOperatorId(UserContext.getUserId()); tx.setRemark(reason); tx.setCreatedAt(LocalDateTime.now());
        try {
            txnMapper.insert(tx);
        } catch (DuplicateKeyException e) {
            throw new BizException(409, 40903, "幂等拦截：重复请求号未重复扣减库存");
        }

        Map<String, Object> payload = new HashMap<>();
        payload.put("materialId", materialId); payload.put("matId", materialId);
        payload.put("changeType", "OUT"); payload.put("qty", qty);
        payload.put("afterQty", after.getOnHandQty()); payload.put("bizVersion", after.getVersion());
        if ("mq".equalsIgnoreCase(alertTriggerMode)) {
            outboxService.write("SC_STOCK_EVENT:changed", "STOCK", materialId, after.getVersion(), payload);
        }

        auditLogSender.send("领料出库", "物料 ID=" + materialId + " 出库 " + qty + " 剩余 " + after.getOnHandQty() + " 用途：" + reason);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("txnNo", txnNo); res.put("materialId", materialId);
        res.put("outQty", qty); res.put("afterQty", after.getOnHandQty());
        res.put("mqEventWritten", "mq".equalsIgnoreCase(alertTriggerMode));
        res.put("alertTriggerMode", alertTriggerMode);
        return res;
    }

    private void ensureBalanceRow(Long materialId) {
        StockBalance sb = balanceMapper.selectOne(new LambdaQueryWrapper<StockBalance>().eq(StockBalance::getMaterialId, materialId));
        if (sb == null) {
            StockBalance n = new StockBalance();
            n.setMaterialId(materialId); n.setOnHandQty(BigDecimal.ZERO); n.setVersion(0); n.setUpdatedAt(LocalDateTime.now());
            try { balanceMapper.insert(n); } catch (DuplicateKeyException ignored) {}
        }
    }

    public Map<String, Object> pageTxns(int page, int pageSize, Long materialId, String changeType, String bizType) {
        Page<StockTxn> p = txnMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<StockTxn>()
                        .eq(materialId != null, StockTxn::getMaterialId, materialId)
                        .eq(changeType != null && !changeType.isBlank(), StockTxn::getChangeType, changeType)
                        .eq(bizType != null && !bizType.isBlank(), StockTxn::getBizType, bizType)
                        .orderByDesc(StockTxn::getId));
        Map<Long, Map<String, Object>> dict = materialDictSafe();
        Map<Long, String> userNames = new HashMap<>();
        List<Long> uids = p.getRecords().stream().map(StockTxn::getOperatorId).filter(Objects::nonNull).distinct().toList();
        if (!uids.isEmpty()) {
            try {
                var r = systemClient.briefUsers(Map.of("ids", uids));
                if (r != null && r.getData() != null) for (Map<String, Object> m : r.getData()) userNames.put(Long.valueOf(String.valueOf(m.get("userId"))), String.valueOf(m.get("realName")));
            } catch (Exception ignored) {}
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (StockTxn t : p.getRecords()) {
            Map<String, Object> md = dict.get(t.getMaterialId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId()); m.put("txnNo", t.getTxnNo()); m.put("materialId", t.getMaterialId());
            m.put("materialCode", md != null ? md.get("materialCode") : "M-" + t.getMaterialId());
            m.put("materialName", md != null ? md.get("materialName") : "物料#" + t.getMaterialId());
            m.put("changeType", t.getChangeType()); m.put("quantity", t.getQuantity()); m.put("afterQty", t.getAfterQty());
            m.put("bizType", t.getBizType()); m.put("bizNo", t.getBizNo());
            m.put("operatorName", t.getOperatorId() == null ? "MQ消费者" : userNames.getOrDefault(t.getOperatorId(), "用户#" + t.getOperatorId()));
            m.put("remark", t.getRemark()); m.put("createdAt", t.getCreatedAt());
            list.add(m);
        }
        return PageUtils.of(p.getTotal(), (int) p.getCurrent(), (int) p.getSize(), list);
    }

    public Map<Long, Map<String, Object>> materialDictSafe() {
        Map<Long, Map<String, Object>> map = new HashMap<>();
        try {
            var r = systemClient.allMaterials();
            if (r != null && r.getData() != null) for (Map<String, Object> m : r.getData()) map.put(Long.valueOf(String.valueOf(m.get("id"))), m);
        } catch (Exception ignored) {}
        return map;
    }

    public List<Map<String, Object>> monthlyUsage(Long materialId, int months) {
        List<Map<String, Object>> all = txnMapper.monthlyOutByMonth(materialId);
        int from = Math.max(0, all.size() - Math.max(1, months));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : all.subList(from, all.size())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", String.valueOf(row.get("month")));
            m.put("qty", toBd(row.get("qty")));
            out.add(m);
        }
        return out;
    }

    /** 供 StockInboundListener 在幂等执行器事务内调用（不另加 @Transactional） */
    public String applyInboundTx(List<Map<String, Object>> items, String bizNo) {
        int addedCount = 0;
        BigDecimal addedQty = BigDecimal.ZERO;
        List<Long> touched = new ArrayList<>();
        for (Map<String, Object> it : items) {
            Long mid = Long.valueOf(String.valueOf(it.get("materialId")));
            BigDecimal qty = new BigDecimal(String.valueOf(it.get("qty")));
            String idemKey = String.valueOf(it.get("idempotencyKey"));
            if (qty.compareTo(BigDecimal.ZERO) <= 0) continue;
            // 1. 业务幂等键预检（uk_txn_idempotency 唯一索引兜底）
            Long exists = txnMapper.selectCount(new LambdaQueryWrapper<StockTxn>().eq(StockTxn::getIdempotencyKey, idemKey));
            if (exists != null && exists > 0) continue;
            // 2. 原子增加库存余额
            balanceMapper.addStock(mid, qty);
            StockBalance after = balanceMapper.selectOne(new LambdaQueryWrapper<StockBalance>().eq(StockBalance::getMaterialId, mid));
            StockTxn tx = new StockTxn();
            tx.setTxnNo("TX" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS")) + addedCount);
            tx.setIdempotencyKey(idemKey);
            tx.setMaterialId(mid); tx.setChangeType("IN"); tx.setQuantity(qty);
            tx.setAfterQty(after == null ? qty : after.getOnHandQty());
            tx.setBizType("PO_RECEIPT"); tx.setBizNo(bizNo == null ? "ASN-IN" : bizNo.substring(0, Math.min(30, bizNo.length())));
            tx.setOperatorId(null); tx.setRemark("RocketMQ 异步入库（CG_INV_STOCK）"); tx.setCreatedAt(LocalDateTime.now());
            try {
                txnMapper.insert(tx);
                addedCount++;
                addedQty = addedQty.add(qty);
                if (!touched.contains(mid)) touched.add(mid);
            } catch (DuplicateKeyException dup) {
                // 并发下撞唯一键：本次跳过（注意：并发撞键时上面 addStock 需回滚本行增量——MySQL 单行异常时补偿扣回刚加的量）
                balanceMapper.deductStock(mid, qty);
            }
        }
        return "异步入库 " + addedQty.stripTrailingZeros().toPlainString() + " 件（" + addedCount + " 行明细），跳过重复幂等键；触发物料重算 " + touched.size() + " 种";
    }

    public Map<String, Object> stockSnapshot(List<Long> ids) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (ids != null) {
            for (Long mid : ids) {
                StockBalance sb = balanceMapper.selectOne(new LambdaQueryWrapper<StockBalance>().eq(StockBalance::getMaterialId, mid));
                Map<String, Object> m = new HashMap<>();
                m.put("materialId", mid); m.put("onHandQty", sb == null ? BigDecimal.ZERO : sb.getOnHandQty());
                m.put("version", sb == null ? 0 : sb.getVersion());
                out.put(String.valueOf(mid), m);
            }
        }
        return out;
    }

    private BigDecimal toBd(Object o) { return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o)); }
}
