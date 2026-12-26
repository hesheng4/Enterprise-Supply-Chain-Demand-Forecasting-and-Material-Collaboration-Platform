package com.sc.inventory.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(name = "demand-service", contextId = "invDemandDraftClient")
public interface DemandDraftClient {
    @PostMapping("/api/demands")
    Result<Map<String, Object>> createDraft(@RequestBody Map<String, Object> body);
}
