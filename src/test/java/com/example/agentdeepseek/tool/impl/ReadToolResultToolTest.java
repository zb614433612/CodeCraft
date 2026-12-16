package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.ToolResultBudgetConfig;
import com.example.agentdeepseek.conversation.model.entity.ToolResultRaw;
import com.example.agentdeepseek.conversation.service.ToolResultRawService;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.example.agentdeepseek.util.ToolContext;
import com.example.agentdeepseek.util.ToolResultBudget;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 统一截断的「原文存档 + 分页读取」护栏测试。
 *
 * <p>锁住三条链条：① 截断提示里带的 result_id 与落库原文行是同一个值；
 * ② 原文只在「真的被截断」时才存档（未截断不写表）；③ read_tool_result 按
 * result_id + offset/limit 能一页页把原文读回、并如实报出「后面还有多少字符」。</p>
 */
class ReadToolResultToolTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        ToolContext.clear();
    }

    /** 内存版原文存档（只实现本测试要用的行为） */
    private static class StubRawService implements ToolResultRawService {
        final List<ToolResultRaw> saved = new ArrayList<>();

        @Override
        public void saveRaw(Long conversationId, String toolCallId, String toolName, String content) {
            saved.add(new ToolResultRaw(conversationId, toolCallId, toolName, content));
        }

        @Override
        public ToolResultRaw findByToolCallId(Long conversationId, String toolCallId) {
            for (int i = saved.size() - 1; i >= 0; i--) {
                ToolResultRaw r = saved.get(i);
                if (r.getConversationId().equals(conversationId) && r.getToolCallId().equals(toolCallId)) {
                    return r;
                }
            }
            return null;
        }

        @Override
        public void deleteByConversationId(Long conversationId) {
            saved.removeIf(r -> r.getConversationId().equals(conversationId));
        }
    }

    private static ToolResultBudgetConfig budgetCfg(int defaultChars) {
        ToolResultBudgetConfig c = new ToolResultBudgetConfig();
        c.setEnabled(true);
        c.setDefaultChars(defaultChars);
        c.setIncludeGuide(true);
        return c;
    }

    private static String numbered(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append((char) ('0' + (i % 10)));
        }
        return sb.toString();
    }

    // ==================== 1. 截断 → 原文存档 → 分页读回（端到端） ====================

    @Test
    @DisplayName("被截断：提示带 result_id 与剩余字符数，原文存档；read_tool_result 能分页读回")
    void truncateSavesRawAndPagingReadsBack() {
        ToolResultBudget budget = new ToolResultBudget(budgetCfg(1000));
        StubRawService stub = new StubRawService();
        ToolExecutor executor = new ToolExecutor(null, mapper, null, null, null, null, null,
                budget, stub, null, null, null);

        String raw = numbered(2500);
        List<ToolExecutor.ToolCallResult> results =
                List.of(new ToolExecutor.ToolCallResult("call_abc", "command", raw));
        List<ObjectNode> messages = executor.buildToolMessages(results, 7L);

        String content = messages.get(0).path("content").asText();
        assertTrue(content.contains(ToolResultBudget.MARK), "超预算应被统一截断");
        assertTrue(content.contains("read_tool_result"), "应指引用分页工具");
        assertTrue(content.contains("call_abc"), "截断提示里的 result_id 必须与落库键一致");

        assertEquals(1, stub.saved.size(), "被截断的结果应把原文存档一次");
        assertEquals(raw, stub.saved.get(0).getContent(), "存档的必须是未截断的原文");
        assertEquals(2500, stub.saved.get(0).getTotalChars());

        // --- read_tool_result 第一页（offset 取截断标记里给出的已显示字符数） ---
        ToolContext.set("auto", 7L);
        ReadToolResultTool tool = new ReadToolResultTool(mapper, stub);

        ObjectNode page1 = mapper.createObjectNode();
        page1.put("result_id", "call_abc");
        page1.put("limit", 1000);
        String out1 = tool.execute(page1);
        assertTrue(out1.contains("原文共 2500 字符"), "首页应给出原始字符数");
        assertTrue(out1.contains("后面还有 1500 字符"), "首页应提示后面还有多少字符");
        assertTrue(out1.contains(raw.substring(0, 100)), "首页应包含原文开头");

        ObjectNode page2 = mapper.createObjectNode();
        page2.put("result_id", "call_abc");
        page2.put("offset", 1000);
        page2.put("limit", 1000);
        String out2 = tool.execute(page2);
        assertTrue(out2.contains(raw.substring(1000, 1100)), "第二页应接上原文第 1001 字符起的内容");
        assertTrue(out2.contains("后面还有 500 字符"), "第二页应正确算出剩余 500 字符");

        ObjectNode page3 = mapper.createObjectNode();
        page3.put("result_id", "call_abc");
        page3.put("offset", 2000);
        page3.put("limit", 1000);
        String out3 = tool.execute(page3);
        assertTrue(out3.contains(raw.substring(2000)), "末页应包含原文结尾");
        assertTrue(out3.contains("已显示到原文末尾"), "末页应说明已到末尾");
    }

    @Test
    @DisplayName("未截断的结果不写原文存档（上下文里就是全文）")
    void notTruncatedDoesNotSave() {
        ToolResultBudget budget = new ToolResultBudget(budgetCfg(100000));
        StubRawService stub = new StubRawService();
        ToolExecutor executor = new ToolExecutor(null, mapper, null, null, null, null, null,
                budget, stub, null, null, null);

        String raw = "short content";
        List<ToolExecutor.ToolCallResult> results =
                List.of(new ToolExecutor.ToolCallResult("call_short", "command", raw));
        List<ObjectNode> messages = executor.buildToolMessages(results, 7L);

        assertEquals(raw, messages.get(0).path("content").asText());
        assertTrue(stub.saved.isEmpty(), "未截断不应产生原文存档");
    }

    @Test
    @DisplayName("无会话ID时不承诺「原文已存档」：不给 result_id、不落库（避免模型调用后查不到）")
    void noConversationIdDoesNotPromiseArchive() {
        ToolResultBudget budget = new ToolResultBudget(budgetCfg(1000));
        StubRawService stub = new StubRawService();
        ToolExecutor executor = new ToolExecutor(null, mapper, null, null, null, null, null,
                budget, stub, null, null, null);

        String raw = numbered(2500);
        List<ToolExecutor.ToolCallResult> results =
                List.of(new ToolExecutor.ToolCallResult("call_x", "command", raw));
        List<ObjectNode> messages = executor.buildToolMessages(results); // 旧重载 → 无会话ID

        String content = messages.get(0).path("content").asText();
        assertTrue(content.contains("后面还有"), "仍应提示剩余字符数");
        assertFalse(content.contains("result_id="), "不得给出无法生效的 result_id");
        assertTrue(stub.saved.isEmpty(), "无会话ID不应落库");
    }

    // ==================== 2. 参数与异常分支 ====================

    @Test
    @DisplayName("缺少 result_id / 会话上下文缺失 / 引用号不存在 → 各自给出可操作提示")
    void errorBranches() {
        StubRawService stub = new StubRawService();
        ReadToolResultTool tool = new ReadToolResultTool(mapper, stub);

        ObjectNode noId = mapper.createObjectNode();
        assertTrue(tool.execute(noId).contains("缺少参数"), "缺 result_id 应提示必填");

        ToolContext.clear();
        ObjectNode withId = mapper.createObjectNode();
        withId.put("result_id", "call_x");
        assertTrue(tool.execute(withId).contains("缺少会话上下文"), "无会话上下文应明确说明");

        ToolContext.set("auto", 7L);
        assertTrue(tool.execute(withId).contains("未找到"), "引用号查不到时应提示");
    }

    @Test
    @DisplayName("offset 超出原文长度 → 提示已到末尾；limit 超上限被夹紧到 20000")
    void offsetAndLimitBoundaries() {
        StubRawService stub = new StubRawService();
        stub.saveRaw(7L, "call_big", "command", numbered(30000));
        ToolContext.set("auto", 7L);
        ReadToolResultTool tool = new ReadToolResultTool(mapper, stub);

        ObjectNode beyond = mapper.createObjectNode();
        beyond.put("result_id", "call_big");
        beyond.put("offset", 99999);
        assertTrue(tool.execute(beyond).contains("已到末尾"), "offset 超范围应提示");

        ObjectNode hugeLimit = mapper.createObjectNode();
        hugeLimit.put("result_id", "call_big");
        hugeLimit.put("limit", 999999);
        String out = tool.execute(hugeLimit);
        assertTrue(out.contains("本次显示：第 0 - 19999 字符（共 20000 字符）"),
                "limit 必须夹紧到 20000: " + out.substring(0, Math.min(200, out.length())));
        assertTrue(out.contains("后面还有 10000 字符"), "剩余 10000 字符不能一次全给");
        assertFalse(out.contains(numbered(30000)), "不得整份返回原文");
    }

    @Test
    @DisplayName("跨会话隔离：别的会话读不到本次会话的原文")
    void conversationIsolation() {
        StubRawService stub = new StubRawService();
        stub.saveRaw(7L, "call_abc", "command", numbered(500));
        ToolContext.set("auto", 8L);

        ReadToolResultTool tool = new ReadToolResultTool(mapper, stub);
        ObjectNode args = mapper.createObjectNode();
        args.put("result_id", "call_abc");
        assertTrue(tool.execute(args).contains("未找到"), "不同会话的 result_id 不应可读");
    }
}
