package com.sc.procurement.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sc.common.core.PriceMaskUtil;
import com.sc.common.web.util.PageUtils;
import com.sc.procurement.entity.*;
import com.sc.procurement.feign.DemandClient;
import com.sc.procurement.feign.SystemClient;
import com.sc.procurement.mapper.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ProcurementQueryService {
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
    private SystemClient systemClient;
    @Autowired
    private DemandClient demandClient;

    public Map<String, Object> pageOrders(int page, int pageSize, String status, Long supplierId, String poNo) {
        Page<PurchaseOrder> p = poMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<PurchaseOrder>()
                        .eq(status != null && !status.isBlank(), PurchaseOrder::getStatus, status)
                        .eq(supplierId != null, PurchaseOrder::getSupplierId, supplierId)
                        .like(poNo != null && !poNo.isBlank(), PurchaseOrder::getPoNo, poNo)
                        .orderByDesc(PurchaseOrder::getId));
        List<Map<String, Object>> list = buildPoVOList(p.getRecords(), false);
        return PageUtils.of(p.getTotal(), (int) p.getCurrent(), (int) p.getSize(), list);
    }

    public Map<String, Object> orderDetail(Long id, String role) {
        PurchaseOrder po = poMapper.selectById(id);
        if (po == null) throw new com.sc.common.core.BizException(404, 40401, "采购订单不存在");
        boolean owner = false;
        Map<String, Object> vo = buildSinglePoVO(po, role, owner, true);
        vo.put("negotiations", negotiationVOList(id));
        List<DeliveryNote> dns = deliveryMapper.selectList(new LambdaQueryWrapper<DeliveryNote>()
                .eq(DeliveryNote::getPoId, id).orderByDesc(DeliveryNote::getId));
        List<Map<String, Object>> ds = new ArrayList<>();
        for (DeliveryNote d : dns) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId()); m.put("asnNo", d.getAsnNo()); m.put("logisticsNo", d.getLogisticsNo());
            m.put("status", d.getStatus()); m.put("shipDate", d.getShipDate());
            ds.add(m);
        }
        vo.put("deliveries", ds);
        return vo;
    }

    public List<Map<String, Object>> buildPoVOList(List<PurchaseOrder> pos, boolean supplierView) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (pos.isEmpty()) return out;
        Map<Long, String> supNames = supplierNames(pos.stream().map(PurchaseOrder::getSupplierId).toList());
        Map<Long, String> userNames = userNames(pos.stream().map(PurchaseOrder::getBuyerId).toList());
        for (PurchaseOrder po : pos) {
            if (supplierView) {
                out.add(buildSinglePoVO(po, "SUPPLIER", true, false));
            } else {
                out.add(buildSinglePoVO(po, "BUYER", false, false));
            }
        }
        return out;
    }

    public Map<String, Object> buildSinglePoVO(PurchaseOrder po, String role, boolean isOwnerSupplier, boolean includeApplyNo) {
        List<PoItem> items = poItemMapper.selectList(new LambdaQueryWrapper<PoItem>()
                .eq(PoItem::getPoId, po.getId()).orderByAsc(PoItem::getId));
        Map<Long, Map<String, Object>> mats = materialMap(items.stream().map(PoItem::getMaterialId).toList());
        Map<Long, Map<String, Object>> applyInfo = new HashMap<>();
        if (includeApplyNo) {
            List<Long> diIds = items.stream().map(PoItem::getDemandItemId).filter(Objects::nonNull).toList();
            if (!diIds.isEmpty()) {
                try {
                    var r = demandClient.approvedInfo(diIds);
                    if (r != null && r.getData() != null) {
                        for (Map<String, Object> m : r.getData()) applyInfo.put(Long.valueOf(String.valueOf(m.get("demandItemId"))), m);
                    }
                } catch (Exception ignored) {}
            }
        }
        boolean canSee = PriceMaskUtil.canSeePoPrice(role, isOwnerSupplier);
        boolean masked = !canSee;
        String totalStr = PriceMaskUtil.poPrice(po.getTotalAmount(), role, isOwnerSupplier);

        List<Map<String, Object>> itemVOs = new ArrayList<>();
        for (PoItem it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", it.getId());
            if (includeApplyNo || it.getDemandItemId() != null) m.put("demandItemId", it.getDemandItemId());
            if (includeApplyNo) {
                Map<String, Object> ai = applyInfo.get(it.getDemandItemId());
                m.put("applyNo", ai != null ? ai.get("applyNo") : null);
            }
            m.put("materialId", it.getMaterialId());
            Map<String, Object> md = mats.get(it.getMaterialId());
            m.put("materialCode", md != null ? md.get("materialCode") : "M-" + it.getMaterialId());
            m.put("materialName", md != null ? md.get("materialName") : "物料#" + it.getMaterialId());
            if (!("SUPPLIER".equals(role) && !includeApplyNo)) m.put("unit", md != null ? md.get("unit") : "件");
            m.put("quantity", it.getQuantity());
            m.put("unitPrice", PriceMaskUtil.poPrice(it.getUnitPrice(), role, isOwnerSupplier));
            m.put("amount", PriceMaskUtil.poPrice(it.getAmount(), role, isOwnerSupplier));
            m.put("receivedQty", it.getReceivedQty());
            if (includeApplyNo) m.put("remainReceiveQty", it.getQuantity().subtract(it.getReceivedQty()));
            itemVOs.add(m);
        }

        String supName = null;
        List<Map<String, Object>> sb = batchSuppliers(List.of(po.getSupplierId()));
        if (!sb.isEmpty()) supName = String.valueOf(sb.get(0).get("supplierName"));
        String buyerName = null;
        List<Map<String, Object>> ub = batchUsers(List.of(po.getBuyerId()));
        if (!ub.isEmpty()) buyerName = String.valueOf(ub.get(0).get("realName"));

        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", po.getId());
        vo.put("poNo", po.getPoNo());
        vo.put("supplierId", po.getSupplierId());
        if (!("SUPPLIER".equals(role) && !includeApplyNo)) {
            vo.put("supplierName", supName);
            vo.put("buyerId", po.getBuyerId());
            vo.put("buyerName", buyerName);
        }
        vo.put("expectedDate", po.getExpectedDate());
        vo.put("totalAmount", totalStr);
        if (!("SUPPLIER".equals(role) && !includeApplyNo)) vo.put("masked", masked);
        vo.put("status", po.getStatus());
        vo.put("version", po.getVersion());
        if (!("SUPPLIER".equals(role) && !includeApplyNo)) {
            vo.put("cancelReason", po.getCancelReason());
            vo.put("confirmDeadline", po.getConfirmDeadline());
        }
        vo.put("createdAt", po.getCreatedAt());
        vo.put("items", itemVOs);
        return vo;
    }

    public List<Map<String, Object>> negotiationVOList(Long poId) {
        List<PoNegotiation> list = negMapper.selectList(new LambdaQueryWrapper<PoNegotiation>()
                .eq(PoNegotiation::getPoId, poId).orderByAsc(PoNegotiation::getId));
        List<Map<String, Object>> out = new ArrayList<>();
        for (PoNegotiation n : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n.getId()); m.put("oldDate", n.getOldDate()); m.put("proposedDate", n.getProposedDate());
            m.put("reason", n.getReason()); m.put("status", n.getStatus()); m.put("reply", n.getReply());
            m.put("createdAt", n.getCreatedAt()); m.put("handledAt", n.getHandledAt());
            out.add(m);
        }
        return out;
    }

    public Page<PurchaseOrder> portalOrdersPage(Long supplierId, int page, int pageSize, String status) {
        return poMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<PurchaseOrder>()
                        .eq(PurchaseOrder::getSupplierId, supplierId)
                        .eq(status != null && !status.isBlank(), PurchaseOrder::getStatus, status)
                        .orderByDesc(PurchaseOrder::getId));
    }

    public Map<String, Object> deliveryPage(int page, int pageSize, String status, Long poId, Long forcedSupplierId) {
        Page<DeliveryNote> p = deliveryMapper.selectPage(new Page<>(Math.max(1, page), Math.min(100, Math.max(1, pageSize))),
                new LambdaQueryWrapper<DeliveryNote>()
                        .eq(status != null && !status.isBlank(), DeliveryNote::getStatus, status)
                        .eq(poId != null, DeliveryNote::getPoId, poId)
                        .eq(forcedSupplierId != null, DeliveryNote::getSupplierId, forcedSupplierId)
                        .orderByDesc(DeliveryNote::getId));
        List<Map<String, Object>> list = buildDeliveryVOList(p.getRecords());
        return PageUtils.of(p.getTotal(), (int) p.getCurrent(), (int) p.getSize(), list);
    }

    public Map<String, Object> deliveryDetail(Long id) {
        DeliveryNote d = deliveryMapper.selectById(id);
        if (d == null) throw new com.sc.common.core.BizException(404, 40401, "送货单不存在");
        Map<String, Object> vo = buildDeliveryVO(d);
        List<ReceiptRecord> rs = receiptMapper.selectList(new LambdaQueryWrapper<ReceiptRecord>()
                .eq(ReceiptRecord::getDeliveryId, id).orderByDesc(ReceiptRecord::getId));
        List<Map<String, Object>> rl = new ArrayList<>();
        for (ReceiptRecord r : rs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("receiptNo", r.getReceiptNo()); m.put("materialId", r.getMaterialId());
            m.put("receivedQty", r.getReceivedQty()); m.put("receiverId", r.getReceiverId()); m.put("createdAt", r.getCreatedAt());
            rl.add(m);
        }
        vo.put("receipts", rl);
        return vo;
    }

    private List<Map<String, Object>> buildDeliveryVOList(List<DeliveryNote> dns) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DeliveryNote d : dns) out.add(buildDeliveryVO(d));
        return out;
    }

    public Map<String, Object> buildDeliveryVO(DeliveryNote d) {
        List<DeliveryItem> items = deliveryItemMapper.selectList(new LambdaQueryWrapper<DeliveryItem>()
                .eq(DeliveryItem::getDeliveryId, d.getId()).orderByAsc(DeliveryItem::getId));
        Map<Long, Map<String, Object>> mats = materialMap(items.stream().map(DeliveryItem::getMaterialId).toList());
        PurchaseOrder po = poMapper.selectById(d.getPoId());
        String supName = null;
        List<Map<String, Object>> sb = batchSuppliers(List.of(d.getSupplierId()));
        if (!sb.isEmpty()) supName = String.valueOf(sb.get(0).get("supplierName"));
        List<Map<String, Object>> itemVOs = new ArrayList<>();
        for (DeliveryItem it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", it.getId()); m.put("poItemId", it.getPoItemId()); m.put("materialId", it.getMaterialId());
            Map<String, Object> md = mats.get(it.getMaterialId());
            m.put("materialCode", md != null ? md.get("materialCode") : "M-" + it.getMaterialId());
            m.put("materialName", md != null ? md.get("materialName") : "物料#" + it.getMaterialId());
            m.put("shipQty", it.getShipQty()); m.put("receivedQty", it.getReceivedQty());
            m.put("remainQty", it.getShipQty().subtract(it.getReceivedQty()));
            itemVOs.add(m);
        }
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", d.getId()); vo.put("asnNo", d.getAsnNo()); vo.put("poId", d.getPoId());
        vo.put("poNo", po == null ? null : po.getPoNo());
        vo.put("supplierId", d.getSupplierId()); vo.put("supplierName", supName);
        vo.put("logisticsNo", d.getLogisticsNo()); vo.put("shipDate", d.getShipDate()); vo.put("status", d.getStatus());
        vo.put("items", itemVOs);
        return vo;
    }

    public Map<Long, Map<String, Object>> materialMap(List<Long> ids) {
        Map<Long, Map<String, Object>> map = new HashMap<>();
        List<Long> clean = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.isEmpty()) return map;
        try {
            var r = systemClient.batchMaterials(clean);
            if (r != null && r.getData() != null) for (Map<String, Object> m : r.getData()) map.put(Long.valueOf(String.valueOf(m.get("id"))), m);
        } catch (Exception ignored) {}
        return map;
    }

    public List<Map<String, Object>> batchSuppliers(List<Long> ids) {
        try {
            var r = systemClient.batchSuppliers(Map.of("ids", ids));
            return r != null && r.getData() != null ? r.getData() : new ArrayList<>();
        } catch (Exception e) { return new ArrayList<>(); }
    }

    public List<Map<String, Object>> batchUsers(List<Long> ids) {
        try {
            var r = systemClient.briefUsers(Map.of("ids", ids));
            return r != null && r.getData() != null ? r.getData() : new ArrayList<>();
        } catch (Exception e) { return new ArrayList<>(); }
    }

    private Map<Long, String> supplierNames(List<Long> ids) {
        Map<Long, String> m = new HashMap<>();
        for (Map<String, Object> s : batchSuppliers(ids)) m.put(Long.valueOf(String.valueOf(s.get("id"))), String.valueOf(s.get("supplierName")));
        return m;
    }

    private Map<Long, String> userNames(List<Long> ids) {
        Map<Long, String> m = new HashMap<>();
        for (Map<String, Object> s : batchUsers(ids)) m.put(Long.valueOf(String.valueOf(s.get("userId"))), String.valueOf(s.get("realName")));
        return m;
    }
}
