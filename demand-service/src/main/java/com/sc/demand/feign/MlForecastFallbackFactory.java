package com.sc.demand.feign;

import com.sc.common.core.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component
public class MlForecastFallbackFactory implements FallbackFactory<MlForecastFeignClient> {
    private static final Logger log = LoggerFactory.getLogger(MlForecastFallbackFactory.class);

    @Override
    public MlForecastFeignClient create(Throwable cause) {
        log.warn("ML 预测微服务调用失败，触发 Resilience4j 降级：{}", cause == null ? "unknown" : cause.toString());
        return (internalKey, body) -> {
            Map<String, Object> marker = new HashMap<>();
            marker.put("__mlFallback", true);
            marker.put("reason", "ML 预测微服务暂不可用（连接超时或离线，已触发 Resilience4j 熔断降级）："
                    + (cause == null ? "" : cause.getClass().getSimpleName()));
            return Result.ok(marker);
        };
    }
}
