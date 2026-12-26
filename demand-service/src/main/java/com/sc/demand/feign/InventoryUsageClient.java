package com.sc.demand.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@FeignClient(name = "inventory-service", contextId = "demandInventoryUsageClient")
public interface InventoryUsageClient {
    @GetMapping("/internal/inventory/monthly-usage")
    Result<List<Map<String, Object>>> monthlyUsage(@RequestParam("materialId") Long materialId,
                                                    @RequestParam("months") int months);
}
