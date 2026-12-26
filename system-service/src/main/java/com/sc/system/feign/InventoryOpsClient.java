package com.sc.system.feign;

import org.springframework.cloud.openfeign.FeignClient;

@FeignClient(name = "inventory-service", contextId = "sysInventoryOpsClient")
public interface InventoryOpsClient extends ExportSourceOps {
}
