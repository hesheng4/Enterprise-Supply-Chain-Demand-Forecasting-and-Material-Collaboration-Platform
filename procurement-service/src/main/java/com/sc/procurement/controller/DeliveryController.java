package com.sc.procurement.controller;

import com.sc.common.core.Result;
import com.sc.common.web.annotation.RequireRole;
import com.sc.procurement.service.ProcurementQueryService;
import com.sc.procurement.service.PurchaseOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/deliveries")
public class DeliveryController {
    @Autowired
    private ProcurementQueryService queryService;
    @Autowired
    private PurchaseOrderService orderService;

    @GetMapping
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Long poId) {
        return Result.ok(queryService.deliveryPage(page, pageSize, status, poId, null));
    }

    @GetMapping("/{id}")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.ok(queryService.deliveryDetail(id));
    }

    @PostMapping("/{id}/receive")
    @RequireRole({"BUYER", "ADMIN"})
    public Result<Map<String, Object>> receive(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Map<String, Object> data = orderService.receiveDelivery(id, body);
        return Result.ok(orderService.receiveMessage(data), data);
    }
}
