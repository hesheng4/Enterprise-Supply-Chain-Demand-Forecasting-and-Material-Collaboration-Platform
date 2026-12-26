package com.sc.common.core;

import java.math.BigDecimal;
import java.math.RoundingMode;

public class PriceMaskUtil {
    public static String money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** 采购成交价可见规则：BUYER/ADMIN 明文；SUPPLIER 仅本企业订单明文；PLANNER 一律脱敏为 *** */
    public static boolean canSeePoPrice(String role, boolean isOwnerSupplier) {
        if ("BUYER".equals(role) || "ADMIN".equals(role)) return true;
        return "SUPPLIER".equals(role) && isOwnerSupplier;
    }

    public static String poPrice(BigDecimal v, String role, boolean isOwnerSupplier) {
        return canSeePoPrice(role, isOwnerSupplier) ? money(v) : "***";
    }

    public static boolean poPriceMasked(String role, boolean isOwnerSupplier) {
        return !canSeePoPrice(role, isOwnerSupplier);
    }

    /** 内部参考价 refPrice：BUYER/ADMIN 明文，PLANNER 脱敏；SUPPLIER 接口 VO 直接不含此字段 */
    public static String refPrice(BigDecimal v, String role) {
        if ("BUYER".equals(role) || "ADMIN".equals(role)) return money(v);
        return "***";
    }
}
