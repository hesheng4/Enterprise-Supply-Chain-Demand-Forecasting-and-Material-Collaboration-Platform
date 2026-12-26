package com.sc.common.core;

public class BizException extends RuntimeException {
    private final int httpStatus;
    private final int code;

    public BizException(int httpStatus, int code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public static BizException badRequest(String msg) { return new BizException(400, 40001, msg); }
    public static BizException unauthorized(String msg) { return new BizException(401, 40101, msg); }
    public static BizException forbidden(String msg) { return new BizException(403, 40300, msg); }
    public static BizException notFound(String msg) { return new BizException(404, 40401, msg); }
    public static BizException conflict(String msg) { return new BizException(409, 40900, msg); }

    public int getHttpStatus() { return httpStatus; }
    public int getCode() { return code; }
}
