package com.sc.gateway.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.core.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.adapter.WebHttpHandlerBuilder;
import reactor.core.publisher.Mono;

@Configuration
public class GatewayExceptionConfig {
    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionConfig.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Bean
    @Order(-2)
    public ErrorWebExceptionHandler gatewayErrorWebExceptionHandler() {
        return (exchange, ex) -> {
            String path = exchange.getRequest().getURI().getPath();
            HttpStatus status = HttpStatus.SERVICE_UNAVAILABLE;
            int code = 50301;
            String msg = "目标微服务当前不可用或未在 Nacos 上线，请稍后重试";
            if (ex instanceof ResponseStatusException rse) {
                if (rse.getStatusCode().value() == 404) {
                    status = HttpStatus.NOT_FOUND; code = 40401; msg = "接口路径不存在：" + path;
                }
            } else if (ex.getClass().getSimpleName().contains("NotFoundException")) {
                msg = "网关未发现可用的下游微服务实例（请确认对应服务已启动并注册到 Nacos）";
            } else if (ex.getClass().getSimpleName().contains("Timeout")) {
                status = HttpStatus.GATEWAY_TIMEOUT; code = 50401; msg = "网关转发下游微服务超时，请核实单据状态后重试";
            }
            log.warn("网关转发异常 path={} -> {} {}", path, status.value(), ex.getMessage());
            ServerHttpResponse response = exchange.getResponse();
            response.setStatusCode(status);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            try {
                byte[] bytes = mapper.writeValueAsString(Result.fail(code, msg)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                DataBuffer buf = response.bufferFactory().wrap(bytes);
                return response.writeWith(Mono.just(buf));
            } catch (JsonProcessingException e) {
                return response.setComplete();
            }
        };
    }
}
