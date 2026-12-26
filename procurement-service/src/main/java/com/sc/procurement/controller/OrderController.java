package com.sc.procurement.controller;

import com.sc.common.core.Result;
import com.sc.common.web.annotation.RequireRole;
import com.sc.procurement.service.ProcurementQueryService;
import com.sc.procurement.service.PurchaseOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    @Autowired
    private ProcurementQueryService queryService;
    @Autowired
    private PurchaseOrderService orderService;

    @GetMapping
    @RequireRole({"BUYER", "ADMIN"})
    public Result<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Long supplierId,
                                            @RequestParam(required = false) String poNo) {
        return Result.ok(queryService.pageOrders(page, pageSize, status, supplierId, poNo));
    }

    @GetMapping("/{id}")
    @RequireRole({"BUYER", "ADMIN", "PLANNER"})
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        String role = com.sc.common.core.UserContext.getRole();
        return Result.ok(queryService.orderDetail(id, role));
    }

    @PostMapping
    @RequireRole({"BUYER"})
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        return Result.ok("下单成功，已发送给供应商确认", orderService.createOrder(body));
    }

    @PostMapping("/{id}/cancel")
    @RequireRole({"BUYER"})
    public Result<Map<String, Object>> cancel(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return Result.ok("订单已取消，申请下单额度通过 RocketMQ 异步回退", orderService.cancelOrder(id, body));
    }

    @PostMapping("/{id}/negotiations/{negId}/handle")
    @RequireRole({"BUYER"})
    public Result<Map<String, Object>> handleNeg(@PathVariable Long id, @PathVariable Long negId,
                                                 @RequestBody Map<String, Object> body) {
        return Result.ok("异议已处理", orderService.handleNegotiation(id, negId, body));
    }

    @PostMapping("/{id}/remind")
    @RequireRole({"BUYER"})
    public Result<Map<String, Object>> remind(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok("催办提醒已发送给供应商", orderService.remind(id, body == null ? Map.of() : body));
    }
}
