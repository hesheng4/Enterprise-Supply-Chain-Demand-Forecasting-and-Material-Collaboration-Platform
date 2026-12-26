package com.sc.common.core;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class LoginUser {
    private Long userId;
    private String username;
    private String realName;
    private String role;
    private Long supplierId;
    private String token;
    private String traceId;

    public LoginUser(Long userId, String username, String realName, String role, Long supplierId) {
        this.userId = userId;
        this.username = username;
        this.realName = realName;
        this.role = role;
        this.supplierId = supplierId;
    }
}
