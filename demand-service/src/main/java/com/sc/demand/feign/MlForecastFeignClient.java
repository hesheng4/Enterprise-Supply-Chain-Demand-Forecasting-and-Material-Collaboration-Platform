package com.sc.demand.feign;

import com.sc.common.core.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.Map;

@FeignClient(name = "forecast-service", url = "${forecast.ml-url}",
        contextId = "mlForecastClient", fallbackFactory = MlForecastFallbackFactory.class)
public interface MlForecastFeignClient {
    @PostMapping("/predict")
    Result<Map<String, Object>> predict(@RequestHeader("X-Internal-Key") String internalKey,
                                        @RequestBody Map<String, Object> body);
}
