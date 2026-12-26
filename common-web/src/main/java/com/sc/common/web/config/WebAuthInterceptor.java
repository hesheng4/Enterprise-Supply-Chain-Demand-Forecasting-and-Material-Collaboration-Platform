package com.sc.common.web.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sc.common.core.BizException;
import com.sc.common.core.JwtUtil;
import com.sc.common.core.LoginUser;
import com.sc.common.core.Result;
import com.sc.common.core.UserContext;
import com.sc.common.web.annotation.RequireRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

@Component
public class WebAuthInterceptor implements HandlerInterceptor {
    @Autowired
    private JwtUtil jwtUtil;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        String path = request.getRequestURI();
        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) traceId = UUID.randomUUID().toString().substring(0, 8);
        MDC.put("traceId", traceId);
        response.setHeader("X-Trace-Id", traceId);

        // 每次请求先从 JWT 解析身份（只信自己验签的 Token，不信外部 X-User-Id 头）
        UserContext.clear();
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            String token = auth.substring(7);
            try {
                if (jwtUtil.verify(token)) {
                    LoginUser u = jwtUtil.parseUser(token);
                    u.setTraceId(traceId);
                    UserContext.set(u);
                }
            } catch (Exception ignored) {
            }
        }

        if (!(handler instanceof HandlerMethod hm)) return true;

        // 内部 Feign 接口：网关已拦截外部访问，微服务间透传 Token 即可放行（后台定时任务无 Token 也可调）
        if (path.startsWith("/internal/")) return true;
        if (!path.startsWith("/api/")) return true;
        if ("/api/auth/login".equals(path)) return true;

        LoginUser u = UserContext.get();
        if (u == null) {
            writeError(response, 401, 40101, "未登录或登录令牌已过期，请重新登录");
            return false;
        }
        RequireRole rr = hm.getMethodAnnotation(RequireRole.class);
        if (rr == null) rr = hm.getBeanType().getAnnotation(RequireRole.class);
        if (rr != null && !Arrays.asList(rr.value()).contains(u.getRole())) {
            writeError(response, 403, 40300, "当前角色 " + u.getRole() + " 无权执行此操作");
            return false;
        }
        return true;
    }

    private void writeError(HttpServletResponse response, int httpStatus, int code, String msg) throws IOException {
        response.setStatus(httpStatus);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(Result.fail(code, msg)));
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
        MDC.clear();
    }
}
