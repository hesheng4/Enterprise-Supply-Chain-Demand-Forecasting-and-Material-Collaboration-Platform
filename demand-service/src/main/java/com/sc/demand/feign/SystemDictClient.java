package com.sc.demand.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@FeignClient(name = "system-service", contextId = "demandSystemDictClient")
public interface SystemDictClient {
    @GetMapping("/internal/materials/batch")
    Result<List<Map<String, Object>>> batchMaterials(@RequestParam("ids") List<Long> ids);

    @PostMapping("/internal/users/brief")
    Result<List<Map<String, Object>>> briefUsers(@RequestBody Map<String, Object> body);
}
