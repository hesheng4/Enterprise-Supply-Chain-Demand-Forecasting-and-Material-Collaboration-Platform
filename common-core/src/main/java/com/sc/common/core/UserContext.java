package com.sc.common.core;

public class UserContext {
    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    public static void set(LoginUser user) { HOLDER.set(user); }

    public static LoginUser get() { return HOLDER.get(); }

    public static LoginUser require() {
        LoginUser u = HOLDER.get();
        if (u == null) throw BizException.unauthorized("未登录或登录状态已失效，请重新登录");
        return u;
    }

    public static Long getUserId() { return require().getUserId(); }

    public static String getRole() {
        LoginUser u = HOLDER.get();
        return u == null ? null : u.getRole();
    }

    public static Long getSupplierId() {
        LoginUser u = HOLDER.get();
        return u == null ? null : u.getSupplierId();
    }

    public static String getTraceId() {
        LoginUser u = HOLDER.get();
        return u == null ? null : u.getTraceId();
    }

    public static void clear() { HOLDER.remove(); }
}
