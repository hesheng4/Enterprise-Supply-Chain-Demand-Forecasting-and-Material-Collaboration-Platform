package com.sc.procurement.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.sc.common.core.PriceMaskUtil;
import com.sc.common.core.Result;
import com.sc.common.web.util.PageUtils;
import com.sc.procurement.entity.*;
import com.sc.procurement.mapper.*;
import com.sc.procurement.service.ProcurementQueryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@RestController
public class InternalProcurementController {
    @Autowired
    private PurchaseOrderMapper poMapper;
    @Autowired
    private PoItemMapper poItemMapper;
    @Autowired
    private DeliveryNoteMapper deliveryMapper;
    @Autowired
    private DeliveryItemMapper deliveryItemMapper;
    @Autowired
    private ProcurementQueryService queryService;

    @GetMapping("/internal/procurement/in-transit")
    public Result<List<Map<String, Object>>> inTransit(@RequestParam(required = false) List<Long> materialIds) {
        // 在途采购供给 = 已确认/部分到货订单中 (quantity - received_qty) 的合计（采购已发未收也包含在内，不重复计算）
        List<PurchaseOrder> pos = poMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>()
                .in(PurchaseOrder::getStatus, List.of("CONFIRMED", "PART_RECEIVED")));
        Set<Long> poIds = new HashSet<>();
        for (PurchaseOrder p : pos) poIds.add(p.getId());
        Map<Long, BigDecimal> sums = new HashMap<>();
        if (!poIds.isEmpty()) {
            for (PoItem it : poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().in(PoItem::getPoId, poIds))) {
                if (materialIds != null && !materialIds.isEmpty() && !materialIds.contains(it.getMaterialId())) continue;
                BigDecimal rem = it.getQuantity().subtract(it.getReceivedQty());
                if (rem.compareTo(BigDecimal.ZERO) > 0) sums.merge(it.getMaterialId(), rem, BigDecimal::add);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        if (materialIds != null && !materialIds.isEmpty()) {
            for (Long mid : materialIds) {
                Map<String, Object> m = new HashMap<>();
                m.put("materialId", mid); m.put("inTransitQty", sums.getOrDefault(mid, BigDecimal.ZERO));
                out.add(m);
            }
        } else {
            for (var e : sums.entrySet()) {
                Map<String, Object> m = new HashMap<>();
                m.put("materialId", e.getKey()); m.put("inTransitQty", e.getValue());
                out.add(m);
            }
        }
        return Result.ok(out);
    }

    @PostMapping("/internal/exports/query")
    @SuppressWarnings("unchecked")
    public Result<Map<String, Object>> queryExport(@RequestBody Map<String, Object> body) {
        String exportType = String.valueOf(body.getOrDefault("exportType", "PO"));
        String callerRole = body.get("callerRole") == null ? "PLANNER" : String.valueOf(body.get("callerRole"));
        Long callerSupplierId = body.get("callerSupplierId") == null ? null : Long.valueOf(String.valueOf(body.get("callerSupplierId")));
        Map<String, Object> qc = body.get("queryCondition") instanceof Map<?, ?> m ? new HashMap<>((Map<String, Object>) m) : new HashMap<>();
        String status = qc.get("status") == null ? null : String.valueOf(qc.get("status"));

        // 供应商强制本企业过滤，覆盖任何外部 queryCondition.supplierId！
        Long effectiveSupplierId = "SUPPLIER".equals(callerRole) ? callerSupplierId
                : (qc.get("supplierId") != null && !String.valueOf(qc.get("supplierId")).isBlank() ? Long.valueOf(String.valueOf(qc.get("supplierId"))) : null);

        List<Map<String, Object>> rows = new ArrayList<>();
        if ("PO".equals(exportType)) {
            List<PurchaseOrder> pos = poMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>()
                    .eq(status != null && !status.isBlank(), PurchaseOrder::getStatus, status)
                    .eq(effectiveSupplierId != null, PurchaseOrder::getSupplierId, effectiveSupplierId)
                    .orderByDesc(PurchaseOrder::getId).last("LIMIT 10000"));
            Set<Long> matIds = new HashSet<>();
            for (PurchaseOrder po : pos) {
                for (PoItem it : poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().eq(PoItem::getPoId, po.getId()))) {
                    matIds.add(it.getMaterialId());
                }
            }
            Map<Long, Map<String, Object>> mats = queryService.materialMap(new ArrayList<>(matIds));
            for (PurchaseOrder po : pos) {
                String supName = "供应商#" + po.getSupplierId();
                List<Map<String, Object>> sb = queryService.batchSuppliers(List.of(po.getSupplierId()));
                if (!sb.isEmpty()) supName = String.valueOf(sb.get(0).get("supplierName"));
                boolean owner = effectiveSupplierId != null && effectiveSupplierId.equals(po.getSupplierId());
                List<PoItem> items = poItemMapper.selectList(new LambdaQueryWrapper<PoItem>().eq(PoItem::getPoId, po.getId()));
                for (PoItem it : items) {
                    Map<String, Object> md = mats.get(it.getMaterialId());
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("poNo", po.getPoNo()); r.put("supplierName", supName);
                    r.put("materialCode", md != null ? md.get("materialCode") : it.getMaterialId());
                    r.put("materialName", md != null ? md.get("materialName") : "物料#" + it.getMaterialId());
                    r.put("quantity", it.getQuantity());
                    r.put("unitPrice", PriceMaskUtil.poPrice(it.getUnitPrice(), callerRole, owner));
                    r.put("amount", PriceMaskUtil.poPrice(it.getAmount(), callerRole, owner));
                    r.put("totalAmount", PriceMaskUtil.poPrice(po.getTotalAmount(), callerRole, owner));
                    r.put("expectedDate", po.getExpectedDate()); r.put("status", po.getStatus());
                    rows.add(r);
                }
            }
        } else if ("DELIVERY".equals(exportType)) {
            List<DeliveryNote> dns = deliveryMapper.selectList(new LambdaQueryWrapper<DeliveryNote>()
                    .eq(status != null && !status.isBlank(), DeliveryNote::getStatus, status)
                    .eq(effectiveSupplierId != null, DeliveryNote::getSupplierId, effectiveSupplierId)
                    .orderByDesc(DeliveryNote::getId).last("LIMIT 10000"));
            for (DeliveryNote dn : dns) {
                String supName = "供应商#" + dn.getSupplierId();
                List<Map<String, Object>> sb = queryService.batchSuppliers(List.of(dn.getSupplierId()));
                if (!sb.isEmpty()) supName = String.valueOf(sb.get(0).get("supplierName"));
                Map<String, Object> vo = queryService.buildDeliveryVO(dn);
                for (Map<String, Object> it : (List<Map<String, Object>>) vo.get("items")) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("asnNo", dn.getAsnNo()); r.put("poNo", vo.get("poNo")); r.put("supplierName", supName);
                    r.put("materialCode", it.get("materialCode")); r.put("materialName", it.get("materialName"));
                    r.put("shipQty", it.get("shipQty")); r.put("receivedQty", it.get("receivedQty"));
                    r.put("shipDate", dn.getShipDate()); r.put("status", dn.getStatus());
                    rows.add(r);
                }
            }
        }
        return Result.ok(PageUtils.of(rows.size(), 1, 10000, rows));
    }
}
