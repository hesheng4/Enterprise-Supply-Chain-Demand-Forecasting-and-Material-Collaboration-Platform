package com.sc.gateway.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.core.JwtUtil;
import com.sc.common.core.Result;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {
    private static final Set<String> WHITE_LIST = Set.of("/api/auth/login");
    @Autowired
    private JwtUtil jwtUtil;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        if (path.startsWith("/internal/") || path.startsWith("/actuator/")) {
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        String traceId = UUID.randomUUID().toString().substring(0, 8);
        if (WHITE_LIST.contains(path)) {
            return chain.filter(exchange.mutate().request(r -> {
                r.headers(h -> {
                    h.remove("X-User-Id"); h.remove("X-Role");
                    h.remove("X-Supplier-Id"); h.remove("X-Internal-Call");
                });
                r.header("X-Trace-Id", traceId);
            }).build());
        }
        String auth = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer ") || !jwtUtil.verify(auth.substring(7))) {
            return writeJson(exchange.getResponse(), 401, Result.fail(40101, "未登录或登录令牌已过期，请重新登录"));
        }
        return chain.filter(exchange.mutate().request(r -> {
            r.headers(h -> {
                h.remove("X-User-Id"); h.remove("X-Role");
                h.remove("X-Supplier-Id"); h.remove("X-Internal-Call");
            });
            r.header("X-Trace-Id", traceId);
        }).build());
    }

    private Mono<Void> writeJson(ServerHttpResponse response, int status, Result<Object> body) {
        response.setStatusCode(HttpStatus.valueOf(status));
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        try {
            byte[] bytes = new ObjectMapper().writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
            DataBuffer buf = response.bufferFactory().wrap(bytes);
            return response.writeWith(Mono.just(buf));
        } catch (Exception e) {
            return response.setComplete();
        }
    }

    @Override
    public int getOrder() { return -100; }
}
