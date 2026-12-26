package com.sc.system.feign;

import org.springframework.cloud.openfeign.FeignClient;

@FeignClient(name = "demand-service", contextId = "sysDemandOpsClient")
public interface DemandOpsClient extends ExportSourceOps {
}
