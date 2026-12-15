package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.service.impl.FimServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * {@link FimService#fimBaseUrl(String)} 的测试（批次 11d：由 main 自检转为 JUnit）。
 *
 * <p>这是 FIM 客户端里<b>唯一一段我们自己写的字符串处理逻辑</b>，也是最容易错的地方：
 * 聊天配置里的 base_url 有三种常见写法，FIM 需要第四种。写错了不会被编译期发现，
 * 只会在运行时得到一个 404，而错误信息只会说「HTTP 404」，看不出是路径拼错。</p>
 */
class FimServiceBaseUrlTest {

    /** 一条用例：输入的 base_url + 期望的 FIM 地址 */
    private record Case(String name, String input, String expected) {
    }

    @TestFactory
    @DisplayName("fimBaseUrl：各种 base_url 写法都归一到 /beta")
    Stream<DynamicTest> fimBaseUrlCases() {
        List<Case> cases = List.of(
                // ---- 官方写法：裸域名 ----
                new Case("裸域名", "https://api.deepseek.com", "https://api.deepseek.com/beta"),
                // ---- 末尾带斜杠 ----
                new Case("末尾带斜杠", "https://api.deepseek.com/", "https://api.deepseek.com/beta"),
                // ---- 带版本号（OpenAI 兼容客户端的惯例写法）----
                new Case("带 /v1", "https://api.deepseek.com/v1", "https://api.deepseek.com/beta"),
                // ---- 带完整端点（有人会把整条 URL 粘进配置框）----
                new Case("带完整端点", "https://api.deepseek.com/v1/chat/completions",
                        "https://api.deepseek.com/beta"),
                // ---- 已经是 beta：幂等，不能拼成 /beta/beta ----
                new Case("已经是 beta（幂等）", "https://api.deepseek.com/beta",
                        "https://api.deepseek.com/beta"),
                new Case("已经是 beta 带斜杠（幂等）", "https://api.deepseek.com/beta/",
                        "https://api.deepseek.com/beta"),

                // ---- 空值：不能 NPE，回落到官方默认 ----
                new Case("null 输入", null, "https://api.deepseek.com/beta"),
                new Case("空串输入", "", "https://api.deepseek.com/beta"),
                new Case("空白串输入", "   ", "https://api.deepseek.com/beta"),

                // ---- 第三方兼容网关：不能把它的路径段吃掉 ----
                new Case("网关路径", "https://gw.example.com/deepseek",
                        "https://gw.example.com/deepseek/beta"),
                new Case("网关路径带 /v1", "https://gw.example.com/deepseek/v1",
                        "https://gw.example.com/deepseek/beta"),

                // ---- 本地 Ollama（这种其实不会走到 FIM，但函数不能崩）----
                new Case("本地 Ollama", "http://localhost:11434/v1", "http://localhost:11434/beta")
        );

        return cases.stream().map(c -> dynamicTest(c.name(), () -> {
            String actual = FimServiceImpl.fimBaseUrl(c.input());
            assertEquals(c.expected(), actual, "输入 " + display(c.input()));
        }));
    }

    private static String display(String value) {
        return value == null ? "null" : (value.isEmpty() ? "\"\"" : value);
    }
}
