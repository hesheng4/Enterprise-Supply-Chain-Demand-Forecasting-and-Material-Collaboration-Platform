package com.sc.inventory.controller;

import com.sc.common.core.Result;
import com.sc.common.web.annotation.RequireRole;
import com.sc.inventory.service.AlertService;
import com.sc.inventory.service.InventoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class InventoryController {
    @Autowired
    private AlertService alertService;
    @Autowired
    private InventoryService inventoryService;

    @GetMapping("/api/inventory")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) Boolean onlyShortage) {
        return Result.ok(alertService.pageInventory(page, pageSize, keyword, onlyShortage));
    }

    @PostMapping("/api/inventory/issue")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> issue(@RequestBody Map<String, Object> body) {
        return Result.ok("领料出库成功", inventoryService.issueStock(body));
    }

    @GetMapping("/api/inventory/txns")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> txns(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize,
                                            @RequestParam(required = false) Long materialId,
                                            @RequestParam(required = false) String changeType,
                                            @RequestParam(required = false) String bizType) {
        return Result.ok(inventoryService.pageTxns(page, pageSize, materialId, changeType, bizType));
    }

    @GetMapping("/api/alerts")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> alerts(@RequestParam(defaultValue = "1") int page,
                                              @RequestParam(defaultValue = "10") int pageSize,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) String level) {
        return Result.ok(alertService.pageAlerts(page, pageSize, status, level));
    }

    @PostMapping("/api/alerts/recalculate")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> recalculate() {
        Map<String, Object> d = alertService.recalculateNow();
        return Result.ok("重算完成：触发/更新 " + d.get("triggeredCount") + " 条预警，自动关闭 " + d.get("autoClosedCount") + " 条已补足预警", d);
    }

    @PostMapping("/api/alerts/{id}/handle")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> handle(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Map<String, Object> data = alertService.handleAlert(id, body);
        String action = String.valueOf(body.getOrDefault("action", ""));
        String msg = switch (action) {
            case "URGE" -> "催料动作已记录，相关在途供应商将收到催料提醒";
            case "TO_DEMAND" -> "已生成补货申请草稿，请前往需求申请页确认后提交评审";
            case "IGNORE" -> "已忽略该预警并记录忽略原因";
            default -> "处置完成";
        };
        return Result.ok(msg, data);
    }
}
