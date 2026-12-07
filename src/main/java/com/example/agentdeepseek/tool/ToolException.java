package com.example.agentdeepseek.tool;

/**
 * 工具可抛出的<b>结构化失败异常</b>——抛它等于声明「这次失败属于什么类别」。
 *
 * <h3>为什么需要它（而不是让平台穷举错误码）</h3>
 * <p>平台永远不可能预测所有工具的所有失败方式。本异常的设计前提是：
 * <b>工具自己说，平台只兜底</b>。工具想精确报错就抛它；不想精确就抛任意运行时异常，
 * 执行器会把普通异常统一归一化为 {@code INTERNAL}，<b>绝不会丢失失败事实</b>。
 * 因此错误码集合不需要穷举——{@code INTERNAL + 异常类名} 就是无限可扩展的兜底。</p>
 *
 * <h3>message 只写人话，不要自己加前缀</h3>
 * <p>执行器会统一生成「工具执行异常: {message}」文案（这是模型与前端都能识别的固定前缀）。
 * 工具若自己再拼「【参数错误】」之类的标题，会变成「工具执行异常: 【参数错误】…」的双层噪音。
 * 正确写法：{@code throw new ToolException(ToolException.INVALID_ARGS, "file_path 不能为空")}。</p>
 *
 * <h3>错误码约定（粗粒度、稳定、不追求穷举）</h3>
 * <ul>
 *   <li>{@link #INVALID_ARGS} —— 参数缺失 / 格式错误（可指导模型补齐后重试）</li>
 *   <li>{@link #NOT_FOUND} —— 目标资源不存在</li>
 *   <li>{@link #PERMISSION_DENIED} —— 权限或审批拒绝</li>
 *   <li>{@link #TIMEOUT} —— 超时</li>
 *   <li>{@link #INTERNAL} —— 其余一切（默认值；不需要新增枚举）</li>
 * </ul>
 * <p>只有「需要跑不同处理逻辑」（如重试 / 降级 / 提示用户补参）的类别才值得新增编码；
 * 仅仅为了「描述得更准」不要加——那正是枚举爆炸的根源。</p>
 */
public class ToolException extends RuntimeException {

    /** 参数缺失 / 格式错误 */
    public static final String INVALID_ARGS = "INVALID_ARGS";
    /** 目标资源不存在 */
    public static final String NOT_FOUND = "NOT_FOUND";
    /** 权限或审批拒绝 */
    public static final String PERMISSION_DENIED = "PERMISSION_DENIED";
    /** 超时 */
    public static final String TIMEOUT = "TIMEOUT";
    /** 其余一切（默认） */
    public static final String INTERNAL = "INTERNAL";

    /**
     * 执行器补位码：工具调用被声明、但没有产生任何结果（中断 / 结果构建异常 / SSE 断开等）。
     *
     * <p>与上面几个码不同，它<b>不是工具抛出来的</b>，而是执行器补占位消息时写入的——
     * 需要一个独立码是因为前端要提示「任务被中断」而不是「工具执行失败」，
     * 两者的用户动作完全不同（前者重试整轮，后者修参数）。</p>
     */
    public static final String NOT_EXECUTED = "NOT_EXECUTED";

    /** 结构化错误码（粗粒度类别，非错误清单） */
    private final String code;

    public ToolException(String code, String message) {
        super(message);
        this.code = normalizeCode(code);
    }

    public ToolException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = normalizeCode(code);
    }

    public String getCode() {
        return code;
    }

    private static String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            return INTERNAL;
        }
        /*
          列宽保护：tool_error_code 是 VARCHAR(64)。
          工具可能传入自定义码，超长会在落库时失败——而工具消息落库失败可能让
          tool_call 配对出现缺口（上下文断裂，后续所有请求 400），代价远大于
          「错误码被截断」。所以在源头先截断，落库层还有第二道兜底。
         */
        return code.length() <= MAX_CODE_LENGTH ? code : code.substring(0, MAX_CODE_LENGTH);
    }

    /** 错误码最大长度（与 conversation_message.tool_error_code 列宽保持一致） */
    public static final int MAX_CODE_LENGTH = 64;
}
