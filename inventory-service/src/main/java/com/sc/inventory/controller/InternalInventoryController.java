package com.sc.inventory.controller;

import com.sc.common.core.Result;
import com.sc.common.web.util.PageUtils;
import com.sc.inventory.entity.StockBalance;
import com.sc.inventory.mapper.StockBalanceMapper;
import com.sc.inventory.service.AlertService;
import com.sc.inventory.service.InventoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
public class InternalInventoryController {
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private StockBalanceMapper balanceMapper;
    @Autowired
    private AlertService alertService;

    @GetMapping("/internal/inventory/monthly-usage")
    public Result<List<Map<String, Object>>> monthlyUsage(@RequestParam Long materialId,
                                                           @RequestParam(defaultValue = "30") int months) {
        return Result.ok(inventoryService.monthlyUsage(materialId, months));
    }

    @GetMapping("/internal/inventory/stock-snapshot")
    public Result<Map<String, Object>> snapshot(@RequestParam(required = false) List<Long> materialIds) {
        return Result.ok(inventoryService.stockSnapshot(materialIds));
    }

    @PostMapping("/internal/exports/query")
    public Result<Map<String, Object>> queryExport(@RequestBody Map<String, Object> body) {
        String role = body.get("callerRole") == null ? "PLANNER" : String.valueOf(body.get("callerRole"));
        // 导出库存表：行内价格由 PriceMaskUtil.refPrice 按角色脱敏（计划员 ***）
        Map<String, Object> inv = alertService.pageInventory(1, 1000, null, false);
        List<Map<String, Object>> rows = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) inv.get("records");
        // 拿含明文价格字典重新按 callerRole 脱敏，保证源服务脱敏准确
        Map<Long, Object> rawRef = new HashMap<>();
        for (var m : alertService.allMaterials()) rawRef.put(Long.valueOf(String.valueOf(m.get("id"))), m.get("refPrice"));
        for (Map<String, Object> r : records) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("materialCode", r.get("materialCode"));
            row.put("materialName", r.get("materialName"));
            row.put("onHandQty", r.get("onHandQty"));
            row.put("inTransitQty", r.get("inTransitQty"));
            row.put("safetyStock", r.get("safetyStock"));
            Object ref = rawRef.get(Long.valueOf(String.valueOf(r.get("materialId"))));
            row.put("refPrice", ref == null ? (role.equals("PLANNER") ? "***" : "0.00")
                    : (role.equals("PLANNER") ? "***" : String.format("%.2f", new java.math.BigDecimal(String.valueOf(ref)))));
            rows.add(row);
        }
        return Result.ok(PageUtils.of(rows.size(), 1, 10000, rows));
    }
}
