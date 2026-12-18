package com.example.agentdeepseek.ops.acp.client;

/**
 * 方向 B 的失败原因 6 类固定枚举（D-A5 / P-11）。
 *
 * <p>**唯一产出方** = {@code AcpClientHandshake.classify(...)}（真实连接与「测试连接」共用同一套映射）；
 * 前端只做展示，不再自己造第二套分类。</p>
 */
public enum AcpFailureKind {

    /** 未找到启动命令（……请确认已安装并填写绝对路径） */
    COMMAND_NOT_FOUND("未找到启动命令", "请确认已安装并填写绝对路径"),
    /** 工作目录不存在 / 不可访问 */
    WORKDIR_INVALID("工作目录不可用", "请确认该目录存在且当前用户有访问权限"),
    /** 连接超时（握手未在 connect-timeout-sec 内完成） */
    CONNECT_TIMEOUT("连接超时", "请确认该程序能正常启动，或把连接超时调大"),
    /** 子进程启动后立即退出 */
    PROCESS_EXITED("子进程启动后立即退出", "请手动运行该命令看它报什么错"),
    /** 输出非法（连续非法帧 / 不是 JSON-RPC） */
    INVALID_OUTPUT("外部 Agent 响应格式异常", "请确认该程序是 ACP 兼容的 Agent"),
    /** 其它 */
    OTHER("连接失败", "请查看后端日志");

    private final String title;
    private final String nextStep;

    AcpFailureKind(String title, String nextStep) {
        this.title = title;
        this.nextStep = nextStep;
    }

    public String title() {
        return title;
    }

    public String nextStep() {
        return nextStep;
    }

    /** 可读文案（主原因 + 下一步），供 VO 的 failureReason 与试连接 message 使用 */
    public String text(String detail) {
        String base = title + " · " + nextStep;
        if (detail == null || detail.isBlank()) {
            return base;
        }
        return base + "（" + detail + "）";
    }
}
