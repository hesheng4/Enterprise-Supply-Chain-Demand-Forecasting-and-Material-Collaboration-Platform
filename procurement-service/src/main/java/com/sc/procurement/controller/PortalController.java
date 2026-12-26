package com.sc.procurement.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.sc.common.core.BizException;
import com.sc.common.core.Result;
import com.sc.common.core.UserContext;
import com.sc.common.web.annotation.RequireRole;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.util.PageUtils;
import com.sc.procurement.entity.DeliveryNote;
import com.sc.procurement.entity.PurchaseOrder;
import com.sc.procurement.mapper.DeliveryNoteMapper;
import com.sc.procurement.mapper.PurchaseOrderMapper;
import com.sc.procurement.service.ProcurementQueryService;
import com.sc.procurement.service.PurchaseOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/portal")
@RequireRole({"SUPPLIER"})
public class PortalController {
    @Autowired
    private ProcurementQueryService queryService;
    @Autowired
    private PurchaseOrderService orderService;
    @Autowired
    private PurchaseOrderMapper poMapper;
    @Autowired
    private DeliveryNoteMapper deliveryMapper;
    @Autowired
    private AuditLogSender auditLogSender;

    private Long checkSupplierIdParam(Map<String, Object> params) {
        Long own = UserContext.getSupplierId();
        if (own == null) throw new BizException(403, 40300, "供应商账号未绑定 supplierId");
        if (params != null && params.get("supplierId") != null && !String.valueOf(params.get("supplierId")).isBlank()) {
            Long passed = Long.valueOf(String.valueOf(params.get("supplierId")));
            if (!own.equals(passed)) {
                auditLogSender.send("越权访问拦截", "供应商 " + own + " 在门户接口篡改 supplierId 参数为 " + passed);
                throw new BizException(403, 40301, "无权访问该数据（单据不存在或不属于当前供应商）");
            }
        }
        return own;
    }

    @GetMapping("/dashboard")
    public Result<Map<String, Object>> dashboard(@RequestParam Map<String, Object> params) {
        Long sid = checkSupplierIdParam(params);
        PurchaseOrder ownRef = poMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>().eq(PurchaseOrder::getSupplierId, sid).last("LIMIT 1")).stream().findFirst().orElse(null);
        List<Map<String, Object>> suppliers = queryService.batchSuppliers(List.of(sid));
        String supName = !suppliers.isEmpty() ? String.valueOf(suppliers.get(0).get("supplierName")) : "供应商#" + sid;

        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("supplierId", sid);
        m.put("supplierName", supName);
        m.put("pendingConfirmCount", poMapper.selectCount(new LambdaQueryWrapper<PurchaseOrder>().eq(PurchaseOrder::getSupplierId, sid).eq(PurchaseOrder::getStatus, "PENDING_CONFIRM")));
        m.put("disputedCount", poMapper.selectCount(new LambdaQueryWrapper<PurchaseOrder>().eq(PurchaseOrder::getSupplierId, sid).eq(PurchaseOrder::getStatus, "DISPUTED")));
        m.put("confirmedToShipCount", poMapper.selectCount(new LambdaQueryWrapper<PurchaseOrder>().eq(PurchaseOrder::getSupplierId, sid).eq(PurchaseOrder::getStatus, "CONFIRMED")));
        m.put("inTransitAsnCount", deliveryMapper.selectCount(new LambdaQueryWrapper<DeliveryNote>().eq(DeliveryNote::getSupplierId, sid).eq(DeliveryNote::getStatus, "SHIPPED")));
        List<PurchaseOrder> recent = poMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>().eq(PurchaseOrder::getSupplierId, sid).orderByDesc(PurchaseOrder::getId).last("LIMIT 5"));
        m.put("recentOrders", queryService.buildPoVOList(recent, true));
        return Result.ok(m);
    }

    @GetMapping("/orders")
    public Result<Map<String, Object>> orders(@RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "10") int pageSize,
                                              @RequestParam(required = false) String status,
                                              @RequestParam Map<String, Object> params) {
        Long sid = checkSupplierIdParam(params);
        var p = queryService.portalOrdersPage(sid, page, pageSize, status);
        return Result.ok(PageUtils.of(p.getTotal(), (int) p.getCurrent(), (int) p.getSize(), queryService.buildPoVOList(p.getRecords(), true)));
    }

    @GetMapping("/orders/{id}")
    public Result<Map<String, Object>> orderDetail(@PathVariable Long id, @RequestParam Map<String, Object> params) {
        checkSupplierIdParam(params);
        PurchaseOrder po = poMapper.selectById(id);
        orderService.checkPortalAccess(po);
        Map<String, Object> vo = queryService.buildSinglePoVO(po, "SUPPLIER", true, false);
        vo.put("negotiations", queryService.negotiationVOList(id));
        return Result.ok(vo);
    }

    @PostMapping("/orders/{id}/confirm")
    public Result<Map<String, Object>> confirm(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok("已确认按期交货", orderService.confirmOrder(id, body == null ? Map.of() : body));
    }

    @PostMapping("/orders/{id}/dispute")
    public Result<Map<String, Object>> dispute(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return Result.ok("交期异议已提交，等待采购方处理", orderService.disputeOrder(id, body));
    }

    @GetMapping("/deliveries")
    public Result<Map<String, Object>> deliveries(@RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int pageSize,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam Map<String, Object> params) {
        Long sid = checkSupplierIdParam(params);
        return Result.ok(queryService.deliveryPage(page, pageSize, status, null, sid));
    }

    @GetMapping("/deliveries/{id}")
    public Result<Map<String, Object>> deliveryDetail(@PathVariable Long id) {
        Long sid = UserContext.getSupplierId();
        var page = queryService.deliveryPage(1, 100, null, null, sid);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) page.get("records");
        boolean found = records.stream().anyMatch(r -> Long.valueOf(String.valueOf(r.get("id"))).equals(id));
        if (!found) {
            auditLogSender.send("越权访问拦截", "供应商 " + sid + " 尝试查看非本企业送货单 " + id);
            throw new BizException(403, 40301, "无权访问该数据（单据不存在或不属于当前供应商）");
        }
        return Result.ok(queryService.deliveryDetail(id));
    }

    @PostMapping("/deliveries")
    public Result<Map<String, Object>> createAsn(@RequestBody Map<String, Object> body) {
        return Result.ok("发货单已创建并通知采购方", orderService.createAsn(body));
    }
}
