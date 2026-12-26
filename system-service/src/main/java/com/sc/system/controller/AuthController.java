package com.sc.system.controller;

import com.sc.common.core.Result;
import com.sc.common.web.audit.AuditLogSender;
import com.sc.system.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    @Autowired
    private UserService userService;
    @Autowired
    private AuditLogSender auditLogSender;

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@RequestBody Map<String, Object> body) {
        String username = body.get("username") == null ? "" : String.valueOf(body.get("username"));
        String password = body.get("password") == null ? "" : String.valueOf(body.get("password"));
        Map<String, Object> data = userService.login(username, password);
        auditLogSender.sendWithRole("用户登录", "账号 " + username + " 登录成功",
                Long.valueOf(String.valueOf(((Map<?, ?>) data.get("userInfo")).get("userId"))), username,
                String.valueOf(((Map<?, ?>) data.get("userInfo")).get("role")), null);
        return Result.ok("登录成功", data);
    }

    @PostMapping("/logout")
    public Result<Void> logout() {
        auditLogSender.send("退出登录", "用户退出系统");
        return Result.ok("已退出登录", null);
    }

    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        return Result.ok(userService.me());
    }
}
