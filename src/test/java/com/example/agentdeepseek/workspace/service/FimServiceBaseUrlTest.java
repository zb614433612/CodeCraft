package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.service.impl.FimServiceImpl;

/**
 * {@link FimService#fimBaseUrl(String)} 的用例。
 *
 * <p>这是 FIM 客户端里**唯一一段我们自己写的字符串处理逻辑**，也是最容易错的地方：
 * 聊天配置里的 base_url 有三种常见写法，FIM 需要第四种。写错了不会被编译期发现，
 * 只会在运行时得到一个 404，而错误信息只会说「HTTP 404」，看不出是路径拼错。</p>
 *
 * <p>用 main 方法而不是 JUnit，与项目现有测试风格保持一致。</p>
 */
public class FimServiceBaseUrlTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        // ---- 官方写法：裸域名 ----
        check("https://api.deepseek.com", "https://api.deepseek.com/beta");
        // ---- 末尾带斜杠 ----
        check("https://api.deepseek.com/", "https://api.deepseek.com/beta");
        // ---- 带版本号（OpenAI 兼容客户端的惯例写法）----
        check("https://api.deepseek.com/v1", "https://api.deepseek.com/beta");
        // ---- 带完整端点（有人会把整条 URL 粘进配置框）----
        check("https://api.deepseek.com/v1/chat/completions", "https://api.deepseek.com/beta");
        // ---- 已经是 beta：幂等，不能拼成 /beta/beta ----
        check("https://api.deepseek.com/beta", "https://api.deepseek.com/beta");
        check("https://api.deepseek.com/beta/", "https://api.deepseek.com/beta");

        // ---- 空值：不能 NPE，回落到官方默认 ----
        check(null, "https://api.deepseek.com/beta");
        check("", "https://api.deepseek.com/beta");
        check("   ", "https://api.deepseek.com/beta");

        // ---- 第三方兼容网关：不能把它的路径段吃掉 ----
        check("https://gw.example.com/deepseek", "https://gw.example.com/deepseek/beta");
        check("https://gw.example.com/deepseek/v1", "https://gw.example.com/deepseek/beta");

        // ---- 本地 Ollama（这种其实不会走到 FIM，但函数不能崩）----
        check("http://localhost:11434/v1", "http://localhost:11434/beta");

        System.out.println();
        System.out.println("FimServiceBaseUrlTest: passed=" + passed + ", failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void check(String input, String expected) {
        String actual = FimServiceImpl.fimBaseUrl(input);
        if (expected.equals(actual)) {
            passed++;
            System.out.println("[OK]   " + display(input) + "  →  " + actual);
        } else {
            failed++;
            System.out.println("[FAIL] " + display(input) + "  →  " + actual + "（期望 " + expected + "）");
        }
    }

    private static String display(String value) {
        return value == null ? "null" : (value.isEmpty() ? "\"\"" : value);
    }
}
