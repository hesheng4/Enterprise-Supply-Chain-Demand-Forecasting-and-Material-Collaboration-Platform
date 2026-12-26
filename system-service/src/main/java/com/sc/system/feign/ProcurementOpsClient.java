package com.sc.system.feign;

import org.springframework.cloud.openfeign.FeignClient;

@FeignClient(name = "procurement-service", contextId = "sysProcurementOpsClient")
public interface ProcurementOpsClient extends ExportSourceOps {
}
