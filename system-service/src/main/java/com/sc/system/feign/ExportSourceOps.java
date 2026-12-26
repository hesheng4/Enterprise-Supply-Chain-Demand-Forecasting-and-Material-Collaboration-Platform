package com.sc.system.feign;

import com.sc.common.core.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

public interface ExportSourceOps {
    @PostMapping("/internal/exports/query")
    Result<Map<String, Object>> queryExport(@RequestBody Map<String, Object> req);

    @GetMapping("/internal/mq/local-stats")
    Result<Map<String, Object>> localStats();

    @PostMapping("/internal/mq/redeliver")
    Result<Map<String, Object>> redeliver(@RequestBody Map<String, Object> req);

    @PostMapping("/internal/mq/inject")
    Result<Map<String, Object>> inject(@RequestBody Map<String, Object> req);
}
