package com.example.agentdeepseek.util;

import com.example.agentdeepseek.config.ToolResultBudgetConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具结果统一截断器（{@link ToolResultBudget}）单元测试。
 *
 * <h3>锁死哪些约定</h3>
 * <ul>
 *   <li><b>去尾保留头部</b>：只留开头、不保尾（2026-12-17 统一改造）；</li>
 *   <li><b>提示剩余字符数 + 分页引用号</b>：截断标记里写明原文/已显示/剩余字符数，
 *       并给出 read_tool_result 的分页参数；</li>
 *   <li><b>幂等</b>与<b>不突破预算</b>：同一份原文多次裁剪结果必须完全一致，
 *       否则历史重建时前缀缓存每轮失效。</li>
 * </ul>
 */
class ToolResultBudgetTest {

    /** 默认配置（与 application.yml 的正式值保持一致） */
    private static ToolResultBudgetConfig cfg() {
        ToolResultBudgetConfig c = new ToolResultBudgetConfig();
        c.setEnabled(true);
        c.setDefaultChars(12000);
        c.setIncludeGuide(true);
        c.getTools().put("file_explorer", 16000);
        c.getTools().put("command", 10000);
        c.getTools().put("web_fetch", 16000);
        c.getTools().put("web_search", 10000);
        c.getTools().put("execute_sql", 10000);
        return c;
    }

    /** 生成带可识别头尾标记的长文本 */
    private static String longText(int len) {
        String head = "HEAD_START";
        String tail = "TAIL_END";
        StringBuilder sb = new StringBuilder(len);
        sb.append(head);
        while (sb.length() < len - tail.length()) {
            sb.append('x');
        }
        sb.append(tail);
        return sb.toString();
    }

    @Test
    @DisplayName("未超预算原样返回；null / 空串安全返回")
    void noTruncateWhenUnderBudget() {
        String content = "short content";
        assertEquals(content, ToolResultBudget.apply(cfg(), "file_explorer", content));
        assertNull(ToolResultBudget.apply(cfg(), "command", null));
        assertEquals("", ToolResultBudget.apply(cfg(), "command", ""));
    }

    @Test
    @DisplayName("超预算：去尾保留头部（不保留尾部），并带截断标记")
    void truncatesTailKeepsHead() {
        String content = longText(50000);
        String out = ToolResultBudget.apply(cfg(), "command", content, "call_abc123");

        assertTrue(out.length() < content.length(), "超预算应被截断");
        assertTrue(out.contains(ToolResultBudget.MARK), "应含截断标记");
        assertTrue(out.startsWith("HEAD_START"), "应保留头部");
        assertFalse(out.endsWith("TAIL_END"), "去尾截断不应保留尾部");
    }

    @Test
    @DisplayName("截断提示必须写明：已显示/剩余字符数 + 分页引用号 read_tool_result")
    void markerCarriesRemainingCountAndResultId() {
        String content = longText(60000);
        String out = ToolResultBudget.apply(cfg(), "command", content, "call_abc123");

        assertTrue(out.contains("原文共 60000 字符"), "应写明原文字符数: " + out.substring(Math.max(0, out.length() - 400)));
        assertTrue(out.contains("已显示前"), "应写明已显示字符数");
        assertTrue(out.contains("后面还有"), "应写明剩余字符数");
        assertTrue(out.contains("未显示"), "应写明剩余量");
        assertTrue(out.contains("read_tool_result"), "应给出分页读取工具");
        assertTrue(out.contains("call_abc123"), "应带分页引用号 result_id");
        assertTrue(out.contains("result_id="), "应写明 result_id 参数名");
        assertTrue(out.contains("offset="), "应给出 offset 起点");
    }

    @Test
    @DisplayName("截断结果绝不突破预算")
    void resultNeverExceedsBudget() {
        ToolResultBudgetConfig c = cfg();
        for (String tool : new String[]{"file_explorer", "command", "web_fetch", "execute_sql", "unknown_tool"}) {
            int budget = c.resolveBudget(tool);
            String out = ToolResultBudget.apply(c, tool, longText(80000), "call_x");
            assertNotNull(out);
            assertTrue(out.length() <= budget,
                    tool + " 结果长度 " + out.length() + " 未突破预算 " + budget);
        }
    }

    @Test
    @DisplayName("幂等：同一原文多次裁剪结果完全一致；已带标记的内容原样返回")
    void idempotentOnSecondPass() {
        String content = longText(50000);
        String once = ToolResultBudget.apply(cfg(), "command", content, "call_abc");
        String twice = ToolResultBudget.apply(cfg(), "command", once, "call_abc");
        String thrice = ToolResultBudget.apply(cfg(), "command", twice, "call_abc");
        assertEquals(once, twice, "二次截断结果必须不变");
        assertEquals(once, thrice, "三次截断结果必须不变");

        String fake = "abc" + ToolResultBudget.MARK + "def";
        assertEquals(fake, ToolResultBudget.apply(cfg(), "command", fake, "call_abc"));
    }

    @Test
    @DisplayName("isTruncated 判据只认 MARK")
    void isTruncatedHelper() {
        String content = longText(50000);
        String out = ToolResultBudget.apply(cfg(), "command", content, "call_abc");
        assertTrue(ToolResultBudget.isTruncated(out));
        assertFalse(ToolResultBudget.isTruncated(content));
        assertFalse(ToolResultBudget.isTruncated(null));
    }

    @Test
    @DisplayName("按工具分级预算：预算更宽的工具截得更晚；未知工具用默认值；大小写不敏感")
    void perToolBudget() {
        String content = longText(30000);
        String fileOut = ToolResultBudget.apply(cfg(), "file_explorer", content, "call_x");
        String cmdOut = ToolResultBudget.apply(cfg(), "command", content, "call_x");
        assertTrue(fileOut.length() > cmdOut.length(), "file_explorer 预算更宽，输出应更长");
        assertTrue(fileOut.length() <= 16000);
        assertTrue(cmdOut.length() <= 10000);

        String unknown = ToolResultBudget.apply(cfg(), "some_new_tool", content, "call_x");
        assertTrue(unknown.length() <= 12000, "未配置工具用默认预算 12000");

        String upper = ToolResultBudget.apply(cfg(), "FILE_EXPLORER", content, "call_x");
        assertTrue(upper.length() <= 16000 && upper.length() > 10000, "工具名大小写不敏感命中预算");
    }

    @Test
    @DisplayName("预算 <= 0 表示该工具不限制")
    void nonPositiveBudgetMeansUnlimited() {
        ToolResultBudgetConfig c = cfg();
        c.getTools().put("keep_all", 0);
        String content = longText(50000);
        assertEquals(content, ToolResultBudget.apply(c, "keep_all", content, "call_x"));

        c.getTools().put("keep_all_neg", -1);
        assertEquals(content, ToolResultBudget.apply(c, "keep_all_neg", content, "call_x"));
    }

    @Test
    @DisplayName("缺引用号时仍带剩余量提示，但指引降级为「未关联原文存档」")
    void guideWithoutResultId() {
        String out = ToolResultBudget.apply(cfg(), "command", longText(30000), null);
        assertTrue(out.contains("后面还有"), "仍要提示剩余字符数");
        assertFalse(out.contains("result_id="), "无引用号时不应编造 result_id");
        assertTrue(out.contains("未关联原文存档"), "应说明无法分页读取的原因");
    }

    @Test
    @DisplayName("include-guide=false 时不带续读指引，但截断标记与剩余量仍在")
    void guideDisabled() {
        ToolResultBudgetConfig c = cfg();
        c.setIncludeGuide(false);
        String out = ToolResultBudget.apply(c, "command", longText(30000), "call_x");
        assertFalse(out.contains("续读指引"), "关闭指引后不含续读文案");
        assertTrue(out.contains("后面还有"), "关闭指引后仍提示剩余字符数");
        assertTrue(out.contains(ToolResultBudget.MARK));
    }

    @Test
    @DisplayName("总开关关闭时原样返回")
    void disabledSwitch() {
        ToolResultBudgetConfig c = cfg();
        c.setEnabled(false);
        String content = longText(50000);
        assertEquals(content, ToolResultBudget.apply(c, "command", content, "call_x"));
    }

    @Test
    @DisplayName("极小预算：不抛异常、非空、仍带 MARK 且不超预算")
    void tinyBudget() {
        ToolResultBudgetConfig c = cfg();
        c.getTools().put("tiny", 300);
        String out = ToolResultBudget.apply(c, "tiny", longText(5000), "call_x");
        assertNotNull(out);
        assertFalse(out.isEmpty());
        assertTrue(out.contains(ToolResultBudget.MARK), "极小预算仍带标记（保证幂等）");
        assertTrue(out.length() <= 300, "极小预算也不得突破预算");
    }

    @Test
    @DisplayName("提示里的「已显示前 M 字符」必须与实际保留长度一致（按 offset 续读不错位）")
    void markerShownCountMatchesActualHead() {
        ToolResultBudgetConfig c = cfg();
        for (int budget : new int[]{301, 1000, 10000, 12001}) {
            c.getTools().put("t", budget);
            String out = ToolResultBudget.apply(c, "t", longText(50000), "call_abc");
            int markAt = out.indexOf("\n" + ToolResultBudget.MARK);
            assertTrue(markAt > 0, "预算 " + budget + " 应包含标记");
            assertTrue(out.contains("已显示前 " + markAt + " 字符"),
                    "预算 " + budget + " 的标记应写已显示前 " + markAt + " 字符，实际标记: "
                            + out.substring(markAt));
            assertTrue(out.length() <= budget, "预算 " + budget + " 不得被突破（实际 " + out.length() + "）");
        }
    }

    @Test
    @DisplayName("headRatio 字段已停用但保留兼容（夹紧逻辑仍在）")
    void headRatioClampedForCompat() {
        ToolResultBudgetConfig c = cfg();
        c.setHeadRatio(0.01);
        assertTrue(Math.abs(c.resolvedHeadRatio() - 0.2) < 1e-9);
        c.setHeadRatio(5.0);
        assertTrue(Math.abs(c.resolvedHeadRatio() - 0.9) < 1e-9);
    }
}
