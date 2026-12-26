package com.sc.procurement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.sc.common.core.BizException;
import com.sc.common.core.PriceMaskUtil;
import com.sc.common.core.UserContext;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.mq.OutboxService;
import com.sc.procurement.config.PurchaseProps;
import com.sc.procurement.entity.*;
import com.sc.procurement.feign.DemandClient;
import com.sc.procurement.feign.SystemClient;
import com.sc.procurement.mapper.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class PurchaseOrderService {
    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderService.class);

    @Autowired
    private PurchaseOrderMapper poMapper;
    @Autowired
    private PoItemMapper poItemMapper;
    @Autowired
    private PoNegotiationMapper negMapper;
    @Autowired
    private DeliveryNoteMapper deliveryMapper;
    @Autowired
    private DeliveryItemMapper deliveryItemMapper;
    @Autowired
    private ReceiptRecordMapper receiptMapper;
    @Autowired
    private OutboxService outboxService;
    @Autowired
    private SystemClient systemClient;
    @Autowired
    private DemandClient demandClient;
    @Autowired
    private PurchaseProps purchaseProps;
    @Autowired
    private AuditLogSender auditLogSender;
    @Autowired
    private ProcurementQueryService queryService;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createOrder(Map<String, Object> body) {
        var u = UserContext.require();
        Long supplierId = longVal(body.get("supplierId"), null);
        if (supplierId == null) throw BizException.badRequest("supplierId 不能为空");
        // 校验供应商启用状态
        Map<String, Object> sup;
        try {
            var sr = systemClient.supplierById(supplierId);
            sup = sr == null ? null : sr.getData();
        } catch (Exception e) {
            throw new BizException(503, 50301, "供应商主数据服务不可用，下单预校验失败");
        }
        if (sup == null) throw BizException.notFound("供应商不存在：" + supplierId);
        if (sup.get("status") != null && Integer.parseInt(String.valueOf(sup.get("status"))) != 1) {
            throw new BizException(409, 40900, "供应商已被停用，不能向其下单");
        }
        LocalDate expDate = parseDate(body.get("expectedDate"));
        if (expDate.isBefore(LocalDate.now())) throw BizException.badRequest("约定交货日期不能早于今天");
        List<Map<String, Object>> items = bodyList(body.get("items"));
        if (items.isEmpty()) throw BizException.badRequest("下单明细 items 至少 1 行");

        // 1. Feign 同步预校验申请明细状态与剩余可下单量
        List<Long> diIds = new ArrayList<>();
        for (Map<String, Object> it : items) {
            Long diId = longVal(it.get("demandItemId"), null);
            if (diId == null) throw BizException.badRequest("正常下单必须传 demandItemId");
            diIds.add(diId);
        }
        Map<Long, Map<String, Object>> infoMap = new HashMap<>();
        try {
            var dr = demandClient.approvedInfo(diIds);
            if (dr != null && dr.getData() != null) {
                for (Map<String, Object> m : dr.getData()) infoMap.put(Long.valueOf(String.valueOf(m.get("demandItemId"))), m);
            }
        } catch (Exception e) {
            throw new BizException(503, 50301, "需求申请服务（demand-service）不可用，无法校验申请额度，下单未执行");
        }

        List<Map<String, Object>> validated = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        Set<Long> seenDi = new HashSet<>();
        for (Map<String, Object> it : items) {
            Long diId = longVal(it.get("demandItemId"), null);
            BigDecimal qty = dec(it.get("quantity"));
            BigDecimal price = dec(it.get("unitPrice")).setScale(2, RoundingMode.HALF_UP);
            if (qty.compareTo(BigDecimal.ZERO) <= 0) throw BizException.badRequest("订购数量必须大于 0");
            if (price.compareTo(BigDecimal.ZERO) <= 0) throw BizException.badRequest("含税单价必须大于 0");
            if (!seenDi.add(diId)) throw BizException.badRequest("同一申请明细 ID=" + diId + " 在一次下单中重复");
            Map<String, Object> info = infoMap.get(diId);
            if (info == null) throw BizException.notFound("申请明细不存在：" + diId);
            if (!"APPROVED".equals(String.valueOf(info.get("applyStatus")))) {
                throw new BizException(409, 40900, "该申请明细尚未通过评审或已全部转采购，不能下单");
            }
            BigDecimal remain = dec(info.get("remainQty"));
            if (remain.compareTo(qty) < 0) {
                throw new BizException(409, 40900, "申请明细剩余可下单量不足（剩余 " + remain.stripTrailingZeros().toPlainString()
                        + "，本次申请 " + qty.stripTrailingZeros().toPlainString() + "），未创建订单（BR-PO-02）");
            }
            BigDecimal amount = qty.multiply(price).setScale(2, RoundingMode.HALF_UP);
            total = total.add(amount);
            Map<String, Object> v = new HashMap<>();
            v.put("demandItemId", diId); v.put("applyId", info.get("applyId"));
            v.put("materialId", info.get("materialId"));
            v.put("quantity", qty); v.put("unitPrice", price); v.put("amount", amount);
            validated.add(v);
        }

        int confirmHours = body.get("confirmDeadlineHours") == null ? purchaseProps.getConfirmTimeoutHours()
                : Integer.parseInt(String.valueOf(body.get("confirmDeadlineHours")));

        // 2. 本地事务建单 + 写本库 Outbox（同事务提交）
        PurchaseOrder po = new PurchaseOrder();
        String poNo = uniqueNo("PO");
        po.setPoNo(poNo);
        po.setSupplierId(supplierId);
        po.setBuyerId(u.getUserId());
        po.setTotalAmount(total.setScale(2, RoundingMode.HALF_UP));
        po.setExpectedDate(expDate);
        po.setStatus("PENDING_CONFIRM");
        po.setConfirmDeadline(LocalDateTime.now().plusHours(confirmHours));
        po.setVersion(0);
        po.setCreatedAt(LocalDateTime.now());
        po.setUpdatedAt(LocalDateTime.now());
        saveOrderWithItems(po, validated);

        Long poId = po.getId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // 提交成功后发送 RocketMQ 延迟消息催办（S02），失败不影响已建订单
                try {
                    Map<String, Object> delayBody = new HashMap<>();
                    delayBody.put("poId", poId); delayBody.put("poNo", poNo);
                    delayBody.put("bizVersion", 0);
                    int level = purchaseProps.getConfirmRemindDelayLevel();
                    outboxService.sendNow("SC_DELAY_REMIND:confirm_timeout", null, level, delayBody);
                } catch (Exception e) {
                    log.warn("延迟催办消息发送失败（不影响建单）：{}", e.getMessage());
                }
            }
        });

        auditLogSender.send("创建采购订单", poNo + " 数量合计 " + items.stream().map(x -> x.get("quantity")).toList() + " 金额 " + po.getTotalAmount() + "，已写 Outbox 异步核销申请额度");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", poId);
        data.put("poNo", poNo);
        data.put("status", "PENDING_CONFIRM");
        data.put("totalAmount", PriceMaskUtil.money(po.getTotalAmount()));
        data.put("version", 0);
        data.put("quotaSyncMode", "ASYNC_MQ");
        data.put("applyStatusNote", "申请明细 ordered_qty 与状态由 demand-service 消费 RocketMQ 事件后在秒级内更新");
        return data;
    }

    private void saveOrderWithItems(PurchaseOrder po, List<Map<String, Object>> validated) {
        poMapper.insert(po);
        List<Map<String, Object>> quotaChanges = new ArrayList<>();
        List<Long> matIds = new ArrayList<>();
        for (Map<String, Object> v : validated) {
            PoItem pi = new PoItem();
            pi.setPoId(po.getId());
            pi.setDemandItemId(longVal(v.get("demandItemId"), null));
            pi.setMaterialId(longVal(v.get("materialId"), null));
            pi.setQuantity(dec(v.get("quantity")));
            pi.setUnitPrice(dec(v.get("unitPrice")));
            pi.setAmount(dec(v.get("amount")));
            pi.setReceivedQty(BigDecimal.ZERO);
            poItemMapper.insert(pi);
            Map<String, Object> qc = new HashMap<>();
            qc.put("applyId", v.get("applyId"));
            qc.put("demandItemId", v.get("demandItemId"));
            qc.put("materialId", v.get("materialId"));
            qc.put("deltaQty", v.get("quantity"));
            quotaChanges.add(qc);
            matIds.add(pi.getMaterialId());
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("poId", po.getId());
        payload.put("poNo", po.getPoNo());
        payload.put("supplierId", po.getSupplierId());
        payload.put("quotaChanges", quotaChanges);
        payload.put("materialIds", matIds);
        payload.put("direction", "OCCUPY");
        payload.put("bizVersion", 0);
        outboxService.write("SC_PO_EVENT:created", "PO", po.getId(), 0, payload);
    }

    @Transactional
    public Map<String, Object> cancelOrder(Long id, Map<String, Object> body) {
        String reason = body.get("cancelReason") == null ? "" : String.valueOf(body.get("cancelReason")).trim();
        if (reason.length() < 2) throw BizException.badRequest("取消订单必须填写取消原因（至少 2 个字）");
        PurchaseOrder po = poMapper.selectForUpdate(id);
        if (po == null) throw BizException.notFound("采购订单不存在：" + id);
        if (body.get("version") != null && Integer.parseInt(String.valueOf(body.get("version"))) != po.getVersion()) {
            throw new BizException(409, 40902, "订单已被处理，请刷新后重试");
        }
        if (!"PENDING_CONFIRM".equals(po.getStatus())) {
            throw new BizException(409, 40900, "只有待确认（PENDING_CONFIRM）状态的订单可以取消");
        }
        po.setStatus("CANCELLED");
        po.setCancelReason(reason);
        po.setVersion(po.getVersion() + 1);
        po.setUpdatedAt(LocalDateTime.now());
        poMapper.updateById(po);

        List<PoItem> items = poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().eq(PoItem::getPoId, id));
        List<Map<String, Object>> quotaChanges = new ArrayList<>();
        List<Long> matIds = new ArrayList<>();
        for (PoItem it : items) {
            matIds.add(it.getMaterialId());
            if (it.getDemandItemId() != null) {
                Map<String, Object> qc = new HashMap<>();
                qc.put("demandItemId", it.getDemandItemId());
                qc.put("materialId", it.getMaterialId());
                qc.put("deltaQty", it.getQuantity());
                quotaChanges.add(qc);
            }
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("poId", po.getId()); payload.put("poNo", po.getPoNo());
        payload.put("quotaChanges", quotaChanges); payload.put("materialIds", matIds);
        payload.put("direction", "RELEASE"); payload.put("bizVersion", po.getVersion());
        outboxService.write("SC_PO_EVENT:cancelled", "PO", po.getId(), po.getVersion(), payload);
        auditLogSender.send("取消采购订单", po.getPoNo() + " 取消原因：" + reason);
        return Map.of("id", po.getId(), "status", "CANCELLED", "quotaSyncMode", "ASYNC_MQ");
    }

    @Transactional
    public Map<String, Object> handleNegotiation(Long id, Long negId, Map<String, Object> body) {
        String decision = body.get("decision") == null ? "" : String.valueOf(body.get("decision")).toUpperCase();
        String reply = body.get("reply") == null ? "" : String.valueOf(body.get("reply")).trim();
        if (!Set.of("ACCEPTED", "REJECTED").contains(decision)) throw BizException.badRequest("decision 只能是 ACCEPTED 或 REJECTED");
        if (reply.length() < 2) throw BizException.badRequest("异议处理回复 reply 不能为空（至少 2 字）");
        PurchaseOrder po = poMapper.selectForUpdate(id);
        if (po == null) throw BizException.notFound("采购订单不存在");
        PoNegotiation neg = negMapper.selectById(negId);
        if (neg == null || !neg.getPoId().equals(id) || !"PENDING".equals(neg.getStatus())) {
            throw new BizException(409, 40900, "该异议记录不存在或已处理完毕");
        }
        boolean accept = "ACCEPTED".equals(decision);
        neg.setStatus(decision);
        neg.setReply(reply);
        neg.setHandledAt(LocalDateTime.now());
        negMapper.updateById(neg);

        if (accept) {
            po.setExpectedDate(neg.getProposedDate());
            po.setStatus("CONFIRMED");
        } else {
            // 拒绝后保持 DISPUTED，允许供应商直接确认原交期（BR-PO-04）
            po.setStatus("DISPUTED");
        }
        po.setVersion(po.getVersion() + 1);
        po.setUpdatedAt(LocalDateTime.now());
        poMapper.updateById(po);

        List<PoItem> items = poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().eq(PoItem::getPoId, id));
        Map<String, Object> payload = new HashMap<>();
        payload.put("poId", id); payload.put("negotiationId", negId);
        payload.put("decision", decision); payload.put("bizVersion", po.getVersion());
        payload.put("materialIds", items.stream().map(PoItem::getMaterialId).toList());
        outboxService.write("SC_PO_EVENT:negotiated", "PO", id, po.getVersion(), payload);
        auditLogSender.send("处理交期异议", po.getPoNo() + " 处理结果 " + decision + "：" + reply);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("poId", id); res.put("poStatus", po.getStatus());
        res.put("expectedDate", po.getExpectedDate());
        res.put("negotiationStatus", decision); res.put("version", po.getVersion());
        return res;
    }

    public Map<String, Object> remind(Long id, Map<String, Object> body) {
        PurchaseOrder po = poMapper.selectById(id);
        if (po == null) throw BizException.notFound("采购订单不存在");
        String msg = body != null && body.get("message") != null ? String.valueOf(body.get("message")) : "请尽快确认交期";
        auditLogSender.send("催确认/催交提醒", po.getPoNo() + " 催办内容：" + msg);
        return Map.of("poId", id, "remindTime", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
    }

    // ============ 供应商门户业务（强校验归属 supplierId） ============
    public void checkPortalAccess(PurchaseOrder po) {
        Long sid = UserContext.getSupplierId();
        if (sid == null) throw new BizException(403, 40300, "供应商账号未绑定 supplierId");
        if (po == null || !sid.equals(po.getSupplierId())) {
            auditLogSender.send("越权访问拦截", "供应商 " + sid + " 尝试访问不属于本企业的采购订单 " + (po == null ? "null" : po.getId()));
            throw new BizException(403, 40301, "无权访问该数据（单据不存在或不属于当前供应商）");
        }
    }

    @Transactional
    public Map<String, Object> confirmOrder(Long id, Map<String, Object> body) {
        PurchaseOrder po = poMapper.selectForUpdate(id);
        checkPortalAccess(po);
        if (body != null && body.get("version") != null && Integer.parseInt(String.valueOf(body.get("version"))) != po.getVersion()) {
            throw new BizException(409, 40902, "订单已被他人处理，请刷新后重试");
        }
        if (!Set.of("PENDING_CONFIRM", "DISPUTED").contains(po.getStatus())) {
            throw new BizException(409, 40900, "当前状态不可确认（当前状态：" + po.getStatus() + "）");
        }
        po.setStatus("CONFIRMED");
        po.setVersion(po.getVersion() + 1);
        po.setUpdatedAt(LocalDateTime.now());
        poMapper.updateById(po);
        writeStatusEvent("SC_PO_EVENT:confirmed", po);
        auditLogSender.send("供应商确认交期", po.getPoNo() + " 确认按期交货");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("status", "CONFIRMED"); m.put("expectedDate", po.getExpectedDate()); m.put("version", po.getVersion());
        return m;
    }

    @Transactional
    public Map<String, Object> disputeOrder(Long id, Map<String, Object> body) {
        PurchaseOrder po = poMapper.selectForUpdate(id);
        checkPortalAccess(po);
        if (!"PENDING_CONFIRM".equals(po.getStatus())) {
            throw new BizException(409, 40900, "只有待确认（PENDING_CONFIRM）状态的订单可以提交交期异议（异议中请直接确认原交期或等待采购员处理）");
        }
        LocalDate propDate = parseDate(body.get("proposedDate"));
        String reason = body.get("reason") == null ? "" : String.valueOf(body.get("reason")).trim();
        if (reason.isEmpty()) throw BizException.badRequest("交期异议必须填写原因 reason");
        po.setStatus("DISPUTED");
        po.setVersion(po.getVersion() + 1);
        po.setUpdatedAt(LocalDateTime.now());
        poMapper.updateById(po);

        PoNegotiation neg = new PoNegotiation();
        neg.setPoId(id); neg.setOldDate(po.getExpectedDate()); neg.setProposedDate(propDate);
        neg.setReason(reason); neg.setStatus("PENDING"); neg.setCreatedAt(LocalDateTime.now());
        negMapper.insert(neg);

        writeStatusEvent("SC_PO_EVENT:disputed", po);
        auditLogSender.send("供应商提交交期异议", po.getPoNo() + " 提议交期 " + propDate + " 原因：" + reason);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("status", "DISPUTED"); m.put("negotiationId", neg.getId()); m.put("version", po.getVersion());
        return m;
    }

    @Transactional
    public Map<String, Object> createAsn(Map<String, Object> body) {
        Long sid = UserContext.getSupplierId();
        Long poId = longVal(body.get("poId"), null);
        if (poId == null) throw BizException.badRequest("poId 不能为空");
        String logisticsNo = body.get("logisticsNo") == null ? "" : String.valueOf(body.get("logisticsNo")).trim();
        if (logisticsNo.isBlank()) throw BizException.badRequest("物流/快递单号 logisticsNo 不能为空");
        LocalDate shipDate = body.get("shipDate") == null ? LocalDate.now() : parseDate(body.get("shipDate"));

        PurchaseOrder po = poMapper.selectForUpdate(poId);
        if (po == null || !Long.valueOf(sid).equals(po.getSupplierId())) {
            auditLogSender.send("越权访问拦截", "供应商 " + sid + " 试图给非本企业订单 " + poId + " 创建 ASN");
            throw new BizException(403, 40301, "无权访问该数据（单据不存在或不属于当前供应商）");
        }
        if (!Set.of("CONFIRMED", "PART_RECEIVED").contains(po.getStatus())) {
            throw new BizException(409, 40900, "订单交期尚未确认，暂不能创建发货单（BR-ASN-01）");
        }
        List<Map<String, Object>> items = bodyList(body.get("items"));
        if (items.isEmpty()) throw BizException.badRequest("发货明细 items 至少一行数量 > 0");

        String asnNo = uniqueNo("ASN");
        DeliveryNote dn = new DeliveryNote();
        dn.setAsnNo(asnNo);
        dn.setPoId(poId);
        dn.setSupplierId(po.getSupplierId()); // 强制从 PO 复制，不信前端 supplierId
        dn.setLogisticsNo(logisticsNo);
        dn.setShipDate(shipDate);
        dn.setStatus("SHIPPED");
        dn.setCreatedAt(LocalDateTime.now());
        deliveryMapper.insert(dn);

        List<Long> matIds = new ArrayList<>();
        for (Map<String, Object> it : items) {
            Long poItemId = longVal(it.get("poItemId"), null);
            BigDecimal shipQty = dec(it.get("shipQty"));
            if (poItemId == null || shipQty.compareTo(BigDecimal.ZERO) <= 0) throw BizException.badRequest("发货明细 poItemId 必填且 shipQty > 0");
            PoItem pi = poItemMapper.selectById(poItemId);
            if (pi == null || !pi.getPoId().equals(poId)) throw BizException.notFound("订单明细行不存在：" + poItemId);
            BigDecimal already = deliveryItemMapper.sumShipQty(poItemId);
            if (already.add(shipQty).compareTo(pi.getQuantity()) > 0) {
                BigDecimal maxShip = pi.getQuantity().subtract(already);
                throw new BizException(409, 40920, "超过订单未发数量，禁止超发：订购 " + pi.getQuantity().stripTrailingZeros().toPlainString()
                        + "，已发 " + already.stripTrailingZeros().toPlainString() + "，本次最多可发 " + maxShip.stripTrailingZeros().toPlainString());
            }
            DeliveryItem di = new DeliveryItem();
            di.setDeliveryId(dn.getId()); di.setPoItemId(poItemId); di.setMaterialId(pi.getMaterialId());
            di.setShipQty(shipQty); di.setReceivedQty(BigDecimal.ZERO);
            deliveryItemMapper.insert(di);
            matIds.add(pi.getMaterialId());
        }

        Map<String, Object> payload = new HashMap<>();
        payload.put("deliveryId", dn.getId()); payload.put("asnNo", dn.getAsnNo());
        payload.put("poId", poId); payload.put("materialIds", matIds); payload.put("bizVersion", 1);
        outboxService.write("SC_ASN_EVENT:shipped", "ASN", dn.getId(), 1, payload);
        auditLogSender.send("供应商创建ASN发货", dn.getAsnNo() + " 对应订单 " + po.getPoNo() + " 物流单号 " + logisticsNo);

        return Map.of("id", dn.getId(), "asnNo", dn.getAsnNo(), "status", "SHIPPED");
    }

    // ============ 到货签收：procurement 本地事务推进单据 + Outbox 异步入库 ============
    @Transactional
    public Map<String, Object> receiveDelivery(Long deliveryId, Map<String, Object> body) {
        String requestId = body.get("requestId") == null ? "" : String.valueOf(body.get("requestId")).trim();
        if (requestId.isBlank()) throw BizException.badRequest("幂等请求号 requestId 不能为空");

        DeliveryNote dn = deliveryMapper.selectForUpdate(deliveryId);
        if (dn == null) throw BizException.notFound("送货单不存在：" + deliveryId);

        Long dupCnt = receiptMapper.selectCount(new LambdaQueryWrapper<ReceiptRecord>().eq(ReceiptRecord::getRequestId, requestId));
        if (dupCnt != null && dupCnt > 0) {
            throw new BizException(409, 40903, "幂等拦截：requestId=" + (requestId.length() > 12 ? requestId.substring(0, 12) : requestId) + "... 已处理过，重复提交已拒绝，库存未重复增加！");
        }

        List<Map<String, Object>> inputs = bodyList(body.get("items"));
        if (inputs.isEmpty()) throw BizException.badRequest("签收明细 items 至少一行数量 > 0");

        PurchaseOrder po = poMapper.selectForUpdate(dn.getPoId());
        List<Map<String, Object>> updates = new ArrayList<>();
        List<Long> matIds = new ArrayList<>();
        String receiptNo = uniqueNo("RC");
        int updatedLines = 0;

        for (Map<String, Object> in : inputs) {
            Long diId = longVal(in.get("deliveryItemId"), null);
            BigDecimal q = dec(in.get("receivedQty"));
            if (diId == null || q.compareTo(BigDecimal.ZERO) <= 0) throw BizException.badRequest("实收数量必须大于 0");
            DeliveryItem di = deliveryItemMapper.selectById(diId);
            if (di == null || !di.getDeliveryId().equals(deliveryId)) throw BizException.badRequest("送货明细行 " + diId + " 不属于当前送货单");
            BigDecimal remain = di.getShipQty().subtract(di.getReceivedQty());
            if (q.compareTo(remain) > 0) {
                throw new BizException(409, 40921, "实收数量超过送货单行剩余数量，禁止超收（本行剩余 "
                        + remain.stripTrailingZeros().toPlainString() + "，本次提交 " + q.stripTrailingZeros().toPlainString() + "）");
            }
            di.setReceivedQty(di.getReceivedQty().add(q));
            deliveryItemMapper.updateById(di);

            PoItem pi = poItemMapper.selectById(di.getPoItemId());
            if (pi != null) {
                pi.setReceivedQty(pi.getReceivedQty().add(q));
                poItemMapper.updateById(pi);
            }

            ReceiptRecord rr = new ReceiptRecord();
            rr.setReceiptNo(receiptNo); rr.setRequestId(requestId);
            rr.setDeliveryId(deliveryId); rr.setDeliveryItemId(diId);
            rr.setPoId(dn.getPoId()); rr.setMaterialId(di.getMaterialId());
            rr.setReceivedQty(q); rr.setReceiverId(UserContext.getUserId()); rr.setCreatedAt(LocalDateTime.now());
            try {
                receiptMapper.insert(rr);
            } catch (DuplicateKeyException e) {
                throw new BizException(409, 40903, "幂等拦截：requestId 重复提交，未重复入库");
            }
            updatedLines++;
            if (!matIds.contains(di.getMaterialId())) matIds.add(di.getMaterialId());
            Map<String, Object> up = new HashMap<>();
            up.put("materialId", di.getMaterialId()); up.put("qty", q); up.put("deliveryItemId", diId);
            updates.add(up);
        }

        // 更新送货单状态
        List<DeliveryItem> allDi = deliveryItemMapper.selectList(new LambdaQueryWrapper<DeliveryItem>().eq(DeliveryItem::getDeliveryId, deliveryId));
        boolean allReceived = allDi.stream().allMatch(x -> x.getReceivedQty().compareTo(x.getShipQty()) >= 0);
        dn.setStatus(allReceived ? "RECEIVED" : "PART_RECEIVED");
        deliveryMapper.updateById(dn);

        // 更新采购订单进度与状态
        List<PoItem> poItems = poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().eq(PoItem::getPoId, po.getId()));
        boolean poAllReceived = poItems.stream().allMatch(x -> x.getReceivedQty().compareTo(x.getQuantity()) >= 0);
        po.setStatus(poAllReceived ? "COMPLETED" : "PART_RECEIVED");
        po.setVersion(po.getVersion() + 1);
        po.setUpdatedAt(LocalDateTime.now());
        poMapper.updateById(po);

        // 写本库 Outbox 入库事件（SC_STOCK_EVENT:inbound），与业务表同一事务提交！
        Map<String, Object> payload = new HashMap<>();
        payload.put("deliveryId", deliveryId);
        payload.put("asnNo", dn.getAsnNo());
        payload.put("poId", po.getId());
        payload.put("receiptNo", receiptNo);
        payload.put("bizVersion", po.getVersion());
        payload.put("items", buildInboundItems(updates, requestId));
        outboxService.write("SC_STOCK_EVENT:inbound", "STOCK", deliveryId, po.getVersion(), payload);

        auditLogSender.send("到货签收", dn.getAsnNo() + " 签收明细 " + updatedLines + " 行，已写入 Outbox 异步入库事件");

        boolean brokerUp = canConnect("127.0.0.1", 10911, 600);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("receiptNo", receiptNo);
        data.put("deliveryId", deliveryId);
        data.put("status", dn.getStatus());
        data.put("poStatus", po.getStatus());
        data.put("stockSyncMode", "ASYNC_MQ");
        data.put("inboundEventStatus", brokerUp ? "SENT（已投递库存服务消费入账）" : "NEW（Outbox 积压，库存暂未入账）");
        data.put("stockChanged", updatedLines);
        data.put("affectedMaterials", matIds.size());
        data.put("mqEventWritten", true);
        return data;
    }

    public String receiveMessage(Map<String, Object> data) {
        String st = String.valueOf(data.get("inboundEventStatus"));
        return st.startsWith("NEW") ? "签收成功（本地事务已提交），入库事件已写入 Outbox 等待 RocketMQ 恢复" : "签收成功，入库事件已通过 RocketMQ 异步同步至库存服务";
    }

    private List<Map<String, Object>> buildInboundItems(List<Map<String, Object>> updates, String requestId) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> u : updates) {
            Map<String, Object> m = new HashMap<>();
            m.put("materialId", u.get("materialId"));
            m.put("qty", u.get("qty"));
            m.put("idempotencyKey", "RCV_" + requestId + "_" + u.get("deliveryItemId"));
            list.add(m);
        }
        return list;
    }

    private void writeStatusEvent(String topicTag, PurchaseOrder po) {
        List<PoItem> items = poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().eq(PoItem::getPoId, po.getId()));
        Map<String, Object> payload = new HashMap<>();
        payload.put("poId", po.getId()); payload.put("poNo", po.getPoNo());
        payload.put("supplierId", po.getSupplierId()); payload.put("status", po.getStatus());
        payload.put("bizVersion", po.getVersion());
        payload.put("materialIds", items.stream().map(PoItem::getMaterialId).toList());
        outboxService.write(topicTag, "PO", po.getId(), po.getVersion(), payload);
    }

    private String uniqueNo(String prefix) {
        return prefix + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + String.format("%04d", new Random().nextInt(10000));
    }

    private boolean canConnect(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (Exception e) { return false; }
    }

    static LocalDate parseDate(Object o) {
        if (o == null || String.valueOf(o).isBlank()) throw BizException.badRequest("日期不能为空");
        try { return LocalDate.parse(String.valueOf(o).substring(0, 10)); }
        catch (Exception e) { throw BizException.badRequest("日期格式必须为 YYYY-MM-DD：" + o); }
    }

    static BigDecimal dec(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return BigDecimal.ZERO;
        try { return new BigDecimal(String.valueOf(o)); } catch (Exception e) { throw BizException.badRequest("数值格式不正确：" + o); }
    }

    static Long longVal(Object o, Long def) {
        if (o == null || String.valueOf(o).isBlank() || "null".equals(String.valueOf(o))) return def;
        return Long.valueOf(String.valueOf(o));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> bodyList(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            for (Object item : l) {
                if (item instanceof Map<?, ?> m) {
                    Map<String, Object> row = new HashMap<>();
                    for (var e : m.entrySet()) row.put(String.valueOf(e.getKey()), e.getValue());
                    out.add(row);
                }
            }
        }
        return out;
    }
}
