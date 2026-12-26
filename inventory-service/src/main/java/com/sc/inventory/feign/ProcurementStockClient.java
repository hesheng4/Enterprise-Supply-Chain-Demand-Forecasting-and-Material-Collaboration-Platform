package com.sc.inventory.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@FeignClient(name = "procurement-service", contextId = "invProcurementStockClient")
public interface ProcurementStockClient {
    @GetMapping("/internal/procurement/in-transit")
    Result<List<Map<String, Object>>> inTransit(@RequestParam("materialIds") List<Long> materialIds);
}
