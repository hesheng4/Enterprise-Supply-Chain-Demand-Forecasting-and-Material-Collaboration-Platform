package com.sc.system.controller;

import com.sc.common.core.Result;
import com.sc.common.web.annotation.RequireRole;
import com.sc.system.service.ExportAuditService;
import com.sc.system.service.MqStatusService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class ExportAuditController {
    @Autowired
    private ExportAuditService exportAuditService;
    @Autowired
    private MqStatusService mqStatusService;
    @Value("${app.demo-mode:false}")
    private boolean demoMode;

    @PostMapping("/api/exports")
    @RequireRole({"PLANNER", "BUYER", "SUPPLIER", "ADMIN"})
    public Result<Map<String, Object>> createExport(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> data = exportAuditService.createExport(body == null ? Map.of() : body);
        boolean needApprove = Boolean.TRUE.equals(data.get("needApprove"));
        return Result.ok(exportAuditService.createExportMessage(needApprove), data);
    }

    @GetMapping("/api/exports")
    @RequireRole({"PLANNER", "BUYER", "SUPPLIER", "ADMIN"})
    public Result<Map<String, Object>> listExports(@RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "10") int pageSize,
                                                   @RequestParam(required = false) String status) {
        return Result.ok(com.sc.common.web.util.PageUtils.wrap(exportAuditService.pageExports(page, pageSize, status)));
    }

    @GetMapping("/api/exports/{id}/download")
    @RequireRole({"PLANNER", "BUYER", "SUPPLIER", "ADMIN"})
    public ResponseEntity<Resource> download(@PathVariable Long id) {
        return exportAuditService.download(id);
    }

    @PostMapping("/api/exports/{id}/approve")
    @RequireRole({"ADMIN"})
    public Result<Map<String, Object>> approve(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> d = exportAuditService.approve(id, body == null ? Map.of() : body);
        return Result.ok("审批已提交", d);
    }

    @GetMapping("/api/audit/operations")
    @RequireRole({"ADMIN"})
    public Result<Map<String, Object>> operations(@RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int pageSize,
                                                  @RequestParam(required = false) String action,
                                                  @RequestParam(required = false) String role) {
        return Result.ok(exportAuditService.pageOperations(page, pageSize, action, role));
    }

    @GetMapping("/api/audit/summary")
    @RequireRole({"ADMIN"})
    public Result<Map<String, Object>> summary() {
        return Result.ok(exportAuditService.summary());
    }

    @GetMapping("/api/demo/mq-status")
    @RequireRole({"PLANNER", "BUYER", "SUPPLIER", "ADMIN"})
    public Result<Map<String, Object>> mqStatus() {
        return Result.ok(mqStatusService.status());
    }

    @PostMapping("/api/demo/mq/redeliver/{outboxId}")
    public Result<Map<String, Object>> redeliver(@PathVariable long outboxId,
                                                @RequestParam(required = false, defaultValue = "procurement") String sourceService,
                                                @RequestBody(required = false) Map<String, Object> body) {
        checkDemoAdmin();
        return Result.ok(mqStatusService.redeliver(outboxId, sourceService, body == null ? Map.of() : body));
    }

    @PostMapping("/api/demo/mq/inject")
    public Result<Map<String, Object>> inject(@RequestBody Map<String, Object> body) {
        checkDemoAdmin();
        return Result.ok(mqStatusService.inject(body));
    }

    private void checkDemoAdmin() {
        String role = com.sc.common.core.UserContext.getRole();
        if (!demoMode && !"ADMIN".equals(role)) {
            throw new com.sc.common.core.BizException(403, 40300, "演示注入接口未开启（app.demo-mode=false）");
        }
    }
}
