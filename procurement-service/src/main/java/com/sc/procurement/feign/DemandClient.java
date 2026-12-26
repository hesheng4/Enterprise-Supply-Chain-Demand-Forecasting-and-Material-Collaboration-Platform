package com.sc.procurement.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@FeignClient(name = "demand-service", contextId = "procDemandClient")
public interface DemandClient {
    @GetMapping("/internal/demands/items/approved-info")
    Result<List<Map<String, Object>>> approvedInfo(@RequestParam("ids") List<Long> ids);
}
