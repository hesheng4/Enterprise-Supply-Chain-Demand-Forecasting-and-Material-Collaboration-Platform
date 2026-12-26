package com.sc.common.web.feign;

import com.sc.common.core.UserContext;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.stereotype.Component;

@Component
public class FeignTokenInterceptor implements RequestInterceptor {
    @Override
    public void apply(RequestTemplate template) {
        String token = null;
        String traceId = null;
        if (UserContext.get() != null) {
            token = UserContext.get().getToken();
            traceId = UserContext.getTraceId();
        }
        // 兜底：当内部调用在 HTTP 线程上下文但 UserContext 未装配时，从当前 Servlet 请求头直接透传
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra) {
                jakarta.servlet.http.HttpServletRequest req = sra.getRequest();
                if (token == null) token = req.getHeader("Authorization");
                if (token != null && token.startsWith("Bearer ")) {
                    // 统一规范为不带前缀的原始 token，下方拼接 Bearer
                    token = token.substring(7);
                }
                if (traceId == null) traceId = req.getHeader("X-Trace-Id");
            }
        } catch (Exception ignored) {
        }
        if (token != null && !token.isBlank() && !template.headers().containsKey("Authorization")) {
            template.header("Authorization", token.startsWith("Bearer ") ? token : "Bearer " + token);
        }
        if (traceId != null && !traceId.isBlank() && !template.headers().containsKey("X-Trace-Id")) {
            template.header("X-Trace-Id", traceId);
        }
    }
}
