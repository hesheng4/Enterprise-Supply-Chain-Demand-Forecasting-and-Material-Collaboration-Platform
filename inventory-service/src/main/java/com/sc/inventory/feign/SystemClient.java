package com.sc.inventory.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

@FeignClient(name = "system-service", contextId = "invSystemClient")
public interface SystemClient {
    @GetMapping("/internal/materials/all")
    Result<List<Map<String, Object>>> allMaterials();

    @PostMapping("/internal/users/brief")
    Result<List<Map<String, Object>>> briefUsers(@RequestBody Map<String, Object> body);
}
