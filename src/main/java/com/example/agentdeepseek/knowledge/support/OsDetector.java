package com.example.agentdeepseek.knowledge.support;

import java.util.Locale;

/**
 * 运行环境识别（当前只关心操作系统）。
 *
 * <p>记录经验时把它写进 env_params，检索时据此做「同环境 > 通用 > 异环境」的降权排序——
 * 降权而不淘汰：异环境的经验可能仍然适用，直接过滤会误杀通用经验。</p>
 *
 * <p>放在 support 是因为记录侧（写入 env_params）与检索侧（计算兼容分）都要用同一个口径，
 * 两边各写一份的话，一处改了另一处会悄悄对不上，排序结果就不可解释了。</p>
 */
public final class OsDetector {

    private OsDetector() {
    }

    /**
     * 检测当前操作系统。
     *
     * @return {@code windows} / {@code linux} / {@code mac} / {@code unknown}
     */
    public static String detect() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "mac";
        }
        if (os.contains("linux")) {
            return "linux";
        }
        return "unknown";
    }
}