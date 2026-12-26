package com.sc.common.web.audit;

import com.sc.common.core.UserContext;
import com.sc.common.web.mq.OutboxService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Component
public class AuditLogSender {
    @Autowired
    private OutboxService outboxService;

    /** 异步写操作日志到 RocketMQ SC_AUDIT_LOG:op_log，由 system-service 统一落 db_system.operation_log */
    public void send(String action, String detail) {
        sendWithRole(action, detail, null, null, null, null);
    }

    public void sendWithRole(String action, String detail, Long userId, String userName, String role, String explicitTrace) {
        try {
            Map<String, Object> body = new HashMap<>();
            Long uid = userId != null ? userId : (UserContext.get() != null ? UserContext.getUserId() : null);
            String uname = userName != null ? userName : (UserContext.get() != null ? UserContext.get().getRealName() : "系统/游客");
            String r = role != null ? role : (UserContext.getRole() != null ? UserContext.getRole() : "ANONYMOUS");
            String trace = explicitTrace != null ? explicitTrace : UserContext.getTraceId();
            body.put("userId", uid);
            body.put("userName", uname == null ? "未知" : uname);
            body.put("role", r == null ? "SYSTEM" : r);
            body.put("action", action);
            body.put("detail", detail);
            body.put("traceId", trace);
            try {
                var attrs = (org.springframework.web.context.request.ServletRequestAttributes)
                        org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
                if (attrs != null) body.put("ip", attrs.getRequest().getRemoteAddr());
            } catch (Exception ignored) {}
            outboxService.sendNow("SC_AUDIT_LOG:op_log", null, 0, body);
        } catch (Exception e) {
            // 日志上报失败绝不影响主业务
            System.err.println("[AuditLog] 上报失败（已忽略）: " + e.getMessage());
        }
    }
}
