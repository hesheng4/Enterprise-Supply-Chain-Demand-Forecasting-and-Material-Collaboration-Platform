package com.sc.system.controller;

import com.sc.common.core.Result;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.common.web.annotation.RequireRole;
import com.sc.common.web.util.PageUtils;
import com.sc.system.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/users")
@RequireRole({"ADMIN"})
public class UserController {
    @Autowired
    private UserService userService;
    @Autowired
    private AuditLogSender auditLogSender;

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int pageSize,
                                            @RequestParam(required = false) String role,
                                            @RequestParam(required = false) String keyword) {
        return Result.ok(PageUtils.wrap(userService.pageUsers(page, pageSize, role, keyword)));
    }

    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        Map<String, Object> data = userService.createUser(body);
        auditLogSender.send("新建用户账号", "新建账号 " + data.get("username") + " 角色 " + data.get("role"));
        return Result.ok("账号创建成功", data);
    }

    @PutMapping("/{id}/status")
    public Result<Map<String, Object>> status(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Integer st = body.get("status") == null ? null : Integer.valueOf(String.valueOf(body.get("status")));
        Map<String, Object> data = userService.changeStatus(id, st);
        auditLogSender.send("启停账号", "用户 ID " + id + " 状态改为 " + st);
        return Result.ok("账号状态已更新", data);
    }
}
