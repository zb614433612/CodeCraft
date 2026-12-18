package com.example.agentdeepseek.ops.support;

/**
 * 业务码异常：承载 {@code 40001 / 40002 / 40301 / 40901 / 40902} 这类业务错误码。
 *
 * <p>为什么不用全局异常处理器：{@code common.exception.GlobalExceptionHandler} 只处理
 * 上传超限，业务 {@code RuntimeException} 会落到 Spring 默认错误页（无 code 的 500 文案），
 * 前端无法按 code 分支。业务码统一由 Controller 捕获本异常后返回
 * {@code ApiResponse.error(code, message)}（HTTP 200 + body.code）。</p>
 */
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 业务错误码（随 {@code ApiResponse.code} 回到前端） */
    private final int code;

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
