package com.example.agentdeepseek.workspace.service;

/**
 * 代码格式化（workspace 域）。
 *
 * <p>批次 9b 起为接口，实现见 {@code impl/CodeFormatServiceImpl}。</p>
 */
public interface CodeFormatService {

    /**
     * 该文件路径是否支持格式化。
     *
     * @param path 文件路径或文件名（按扩展名判断）
     * @return 支持返回 true
     */
    boolean supports(String path);

    /** 启动自检：格式化器可用性检查（不可用时只记日志，不影响主链路） */
    void selfCheck();

    /**
     * 格式化 Java 源码。
     *
     * @param content 原始源码
     * @return 格式化后的内容；输入无法解析时返回原文（不抛异常，避免保存动作被格式化失败阻断）
     */
    String formatJava(String content);
}