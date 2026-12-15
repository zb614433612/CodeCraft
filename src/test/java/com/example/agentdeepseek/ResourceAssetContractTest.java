package com.example.agentdeepseek;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内嵌资源资产契约（批次 17 资源工程化）。
 *
 * <p>这些文件不在 Java 源码里，改名/误删时编译器不会报错、只有跑到对应功能才炸。
 * 本测试把它们纳入 mvn test 的守卫范围：</p>
 * <ol>
 *   <li>五个运行期资源必须能从 classpath 加载且非空；</li>
 *   <li>PowerShell 脚本必须纯 ASCII（PS 5.1 以系统 ANSI 解码无 BOM 脚本，
 *       非 ASCII 注释可能吞换行导致解析失败 —— 脚本自身注释里的硬约束）；</li>
 *   <li>内置节假日表必须是合法 JSON（含 years 映射）。</li>
 * </ol>
 */
class ResourceAssetContractTest {

    private static final String SNAPSHOT_JS = "tool/browser/snapshot.js";
    private static final String OCR_PS1 = "tool/desktop/ocr-screen.ps1";
    private static final String UIA_ACT_PS1 = "tool/desktop/uia-act.ps1";
    private static final String UIA_DUMP_PS1 = "tool/desktop/uia-dump.ps1";
    private static final String HOLIDAY_JSON = "llm/support/pricing/cn-holidays.json";

    private static final String[] ALL = {SNAPSHOT_JS, OCR_PS1, UIA_ACT_PS1, UIA_DUMP_PS1, HOLIDAY_JSON};
    private static final String[] PS1 = {OCR_PS1, UIA_ACT_PS1, UIA_DUMP_PS1};

    @Test
    @DisplayName("五个内嵌资源必须都能从 classpath 加载且非空")
    void allAssetsPresent() throws Exception {
        for (String path : ALL) {
            byte[] bytes = read(path);
            assertTrue(bytes.length > 0, "资源为空: " + path);
        }
    }

    @Test
    @DisplayName("PowerShell 脚本必须纯 ASCII（避免 PS 5.1 以 ANSI 解码无 BOM 脚本解析失败）")
    void ps1ScriptsMustBePureAscii() throws Exception {
        for (String path : PS1) {
            byte[] bytes = read(path);
            for (int i = 0; i < bytes.length; i++) {
                assertTrue(bytes[i] >= 0, "非 ASCII 字节: " + path + " @" + i);
            }
        }
    }

    @Test
    @DisplayName("内置节假日表必须是合法 JSON（含 years 映射）")
    void holidayTableIsValidJson() throws Exception {
        JsonNode root = new ObjectMapper().readTree(
                new String(read(HOLIDAY_JSON), StandardCharsets.UTF_8));
        assertTrue(root.path("years").isObject(), "缺少 years 对象");
        assertFalse(root.path("years").isEmpty(), "years 为空");
    }

    private static byte[] read(String path) throws Exception {
        try (InputStream in = ResourceAssetContractTest.class.getResourceAsStream("/" + path)) {
            assertNotNull(in, "资源缺失: " + path);
            return in.readAllBytes();
        }
    }
}
