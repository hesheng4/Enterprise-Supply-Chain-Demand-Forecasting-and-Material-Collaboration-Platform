package com.sc.demand.controller;

import com.sc.common.core.Result;
import com.sc.common.web.annotation.RequireRole;
import com.sc.demand.service.ForecastService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/forecasts")
public class ForecastController {
    @Autowired
    private ForecastService forecastService;

    @GetMapping("/{materialId}/analysis")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<Map<String, Object>> analysis(@PathVariable Long materialId,
                                                @RequestParam(defaultValue = "3") int windowMonths,
                                                @RequestParam(defaultValue = "false") boolean forceRetrain) {
        Map<String, Object> vo = forecastService.analyze(materialId, windowMonths, forceRetrain);
        String msg = Boolean.TRUE.equals(vo.get("degraded")) ? "ML 预测微服务暂不可用，已降级返回本地移动平均建议" : "ok";
        return Result.ok(msg, vo);
    }

    @GetMapping("/records")
    @RequireRole({"PLANNER", "BUYER", "ADMIN"})
    public Result<java.util.List<com.sc.demand.entity.ForecastRecord>> records(@RequestParam(required = false) Long materialId,
                                                                               @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(forecastService.recentRecords(materialId, limit));
    }

    @PostMapping("/{materialId}/run")
    @RequireRole({"PLANNER", "ADMIN"})
    public Result<Map<String, Object>> run(@PathVariable Long materialId,
                                           @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> data = forecastService.runAndSave(materialId, body == null ? Map.of() : body);
        String msg = Boolean.TRUE.equals(data.get("degraded")) ? "预测已留档（ML 降级模式，model_version 标记 fallback）" : "预测已执行并写入 forecast_record 留档";
        return Result.ok(msg, data);
    }
}
