package com.sc.demand.config;

import com.sc.demand.feign.MlForecastFeignClient;
import feign.Target;
import org.springframework.cloud.openfeign.CircuitBreakerNameResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.lang.reflect.Method;

/**
 * Spring Cloud OpenFeign 默认把 CircuitBreaker/TimeLimiter 命名为“类名+方法签名”（如 MlForecastFeignClientpredictStringMap），
 * 导致 resilience4j.*.instances.mlForecastClient 的 5s 超时与 10 次熔断窗口配置不生效（落回默认 1s TimeLimiter）。
 * 这里显式将 ML 客户端映射到 mlForecastClient，内部微服务 Feign 映射到 internalFeign（5s 超时）。
 */
@Configuration
public class MlResilienceConfig {

    @Bean
    public CircuitBreakerNameResolver circuitBreakerNameResolver() {
        return new CircuitBreakerNameResolver() {
            @Override
            public String resolveCircuitBreakerName(String feignClientName, Target<?> target, Method method) {
                boolean isMl = (target != null && target.type() == MlForecastFeignClient.class)
                        || (feignClientName != null && feignClientName.contains("mlForecastClient"));
                return isMl ? "mlForecastClient" : "internalFeign";
            }
        };
    }
}
