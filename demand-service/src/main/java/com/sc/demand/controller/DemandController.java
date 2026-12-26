package com.sc.demand.controller;

import com.sc.common.core.Result;
import com.sc.common.web.annotation.RequireRole;
import com.sc.demand.service.DemandApplyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/demands")
public class DemandController {
    @Autowired
    private DemandApplyService demandService;

    @GetMapping
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Boolean remainingOnly) {
        return Result.ok(demandService.pageDemands(page, pageSize, status, remainingOnly));
    }

    @GetMapping("/{id}")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.ok(demandService.detail(id));
    }

    @PostMapping
    @RequireRole({"PLANNER"})
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        return Result.ok("申请已保存", demandService.create(body));
    }

    @PutMapping("/{id}")
    @RequireRole({"PLANNER"})
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return Result.ok("草稿已更新", demandService.update(id, body));
    }

    @PostMapping("/{id}/submit")
    @RequireRole({"PLANNER"})
    public Result<Map<String, Object>> submit(@PathVariable Long id) {
        return Result.ok("已提交评审", demandService.submit(id));
    }

    @PostMapping("/{id}/review")
    @RequireRole({"PLANNER"})
    public Result<Map<String, Object>> review(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return Result.ok("评审已提交", demandService.review(id, body));
    }

    @PostMapping("/{id}/close")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> close(@PathVariable Long id) {
        return Result.ok("申请单已关闭", demandService.close(id));
    }
}
