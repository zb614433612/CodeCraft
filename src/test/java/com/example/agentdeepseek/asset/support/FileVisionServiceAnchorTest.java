package com.example.agentdeepseek.asset.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 图像注入锚点回归（2026-12-30 前缀断裂修复）。
 *
 * <p>背景：工具循环会在本轮用户消息<b>之后</b>追加系统续写 user（{@code supplement_inject}）
 * 与截图注入 user（{@code desktop_inject}）。旧实现倒序找「最后一条 user」注入图片块，
 * 命中的一定是这些注入消息——它们落库只存纯文本、重建时不会补回块，于是内存有图、库里没图，
 * 跨轮前缀从该条起整段断裂；而真正的用户消息丢了块，下一轮又由 {@code file_reference}
 * 把图补回原位置，同一张图在两个位置来回跳。</p>
 *
 * <p>本测试锁定两条不变式：① 块只注到锚点那条用户消息上；② 锚点失配时放弃注入，
 * 绝不退回去改别的消息。</p>
 */
class FileVisionServiceAnchorTest {

    /** 本轮用户消息落库正文（附件提示 + 原文 + 图片引用占位） */
    private static final String ANCHOR = "帮我看看这张图\n[图片引用] file_asset_id=2979";

    private static Map<String, Object> user(String content) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "user");
        msg.put("content", content);
        return msg;
    }

    private static Map<String, Object> assistant(String content) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "assistant");
        msg.put("content", content);
        return msg;
    }

    private static Map<String, Object> imageBlock(String url) {
        Map<String, Object> imageUrl = new HashMap<>();
        imageUrl.put("url", url);
        Map<String, Object> block = new HashMap<>();
        block.put("type", "image_url");
        block.put("image_url", imageUrl);
        return block;
    }

    @Test
    @DisplayName("锚点命中：块注到本轮用户消息，而不是排在它后面的系统注入消息")
    void injectsIntoAnchoredUserMessageNotTheLaterInjection() {
        Map<String, Object> turnUser = user(ANCHOR);
        // 末尾这条才是「倒序第一条 user」——旧实现会把图注到这里
        Map<String, Object> screenshotInject = user("[系统] 网页截图已由 browser 工具自动注入（browser screenshot）");
        List<Map<String, Object>> messages = new ArrayList<>(
                List.of(user("更早的一轮提问"), assistant("回答"), turnUser,
                        assistant("工具调用"), user("【系统自动续写】上一次工具调用的参数没有接收完整"),
                        screenshotInject));

        boolean injected = FileVisionService.injectBlocksIntoTurnUserMessage(
                messages, List.of(imageBlock("data:image/png;base64,AAA")), ANCHOR);

        assertTrue(injected, "锚点存在时必须注入成功");
        assertInstanceOf(List.class, turnUser.get("content"), "本轮用户消息应被数组化");
        assertInstanceOf(String.class, screenshotInject.get("content"), "截图注入消息不得被改动");
        assertInstanceOf(String.class, messages.get(4).get("content"), "系统续写消息不得被改动");

        @SuppressWarnings("unchecked")
        List<Object> parts = (List<Object>) turnUser.get("content");
        assertEquals(2, parts.size(), "应为 [text, image_url] 两块");
        assertEquals("text", ((Map<?, ?>) parts.get(0)).get("type"), "首块必须是原文 text 块");
        assertEquals("image_url", ((Map<?, ?>) parts.get(1)).get("type"));
        assertEquals(ANCHOR, ((Map<?, ?>) parts.get(0)).get("text"), "原文必须原样保留在首个 text 块");
    }

    @Test
    @DisplayName("锚点失配：放弃注入并返回 false，绝不塞到别的消息上")
    void givesUpWhenAnchorMissing() {
        Map<String, Object> other = user("完全不相干的一条历史消息");
        List<Map<String, Object>> messages = new ArrayList<>(List.of(other));

        boolean injected = FileVisionService.injectBlocksIntoTurnUserMessage(
                messages, List.of(imageBlock("data:image/png;base64,BBB")), ANCHOR);

        assertFalse(injected, "找不到锚点必须返回 false");
        assertEquals("完全不相干的一条历史消息", other.get("content"), "失配时不得改写任何消息");
    }

    @Test
    @DisplayName("幂等：content 已含图片块时不重复追加（重建阶段已补过块）")
    void idempotentWhenBlocksAlreadyPresent() {
        Map<String, Object> turnUser = new HashMap<>();
        turnUser.put("role", "user");
        List<Object> parts = new ArrayList<>();
        Map<String, Object> textBlock = new HashMap<>();
        textBlock.put("type", "text");
        textBlock.put("text", ANCHOR);
        parts.add(textBlock);
        parts.add(imageBlock("data:image/png;base64,CCC"));
        turnUser.put("content", parts);
        List<Map<String, Object>> messages = new ArrayList<>(List.of(turnUser));

        boolean injected = FileVisionService.injectBlocksIntoTurnUserMessage(
                messages, List.of(imageBlock("data:image/png;base64,DDD")), ANCHOR);

        assertTrue(injected, "已含块视为成功（幂等）");
        assertEquals(2, parts.size(), "不得重复追加图片块");
        assertEquals("data:image/png;base64,CCC",
                ((Map<?, ?>) ((Map<?, ?>) parts.get(1)).get("image_url")).get("url"),
                "保留重建阶段补回的那张图");
    }

    @Test
    @DisplayName("警告文本按同一锚点追加，并回报是否改写成功（供调用方决定同步哪一行）")
    void warningsFollowTheSameAnchor() {
        Map<String, Object> turnUser = user(ANCHOR);
        Map<String, Object> laterInject = user("【系统自动续写】请重新发起该工具调用");
        List<Map<String, Object>> messages = new ArrayList<>(List.of(turnUser, laterInject));

        boolean appended = FileVisionService.appendVisionWarnings(
                messages, List.of("图片「shot.png」已失效（deleted），已跳过"), ANCHOR);

        assertTrue(appended, "锚点命中时应改写成功");
        assertTrue(String.valueOf(turnUser.get("content")).contains("图片处理警告"),
                "警告必须拼到本轮用户消息尾部");
        assertEquals(laterInject.get("content"), "【系统自动续写】请重新发起该工具调用",
                "注入消息不得被顺带改写");
    }

    @Test
    @DisplayName("警告锚点失配：返回 false，调用方据此拒绝回写 DB（避免把 A 的正文写进 B 的行）")
    void warningsRefuseOnAnchorMismatch() {
        Map<String, Object> only = user("别的历史消息");
        List<Map<String, Object>> messages = new ArrayList<>(List.of(only));

        assertFalse(FileVisionService.appendVisionWarnings(
                messages, List.of("超限"), ANCHOR), "失配时必须回报 false");
        assertEquals("别的历史消息", only.get("content"));
    }

    @Test
    @DisplayName("数组形态：警告拼进首个 text 块，不再新增独立块（否则重建读不到、跨轮断裂）")
    void warningsMergeIntoFirstTextBlockWhenContentIsArray() {
        Map<String, Object> turnUser = new HashMap<>();
        turnUser.put("role", "user");
        List<Object> parts = new ArrayList<>();
        Map<String, Object> textBlock = new HashMap<>();
        textBlock.put("type", "text");
        textBlock.put("text", ANCHOR);
        parts.add(textBlock);
        parts.add(imageBlock("data:image/png;base64,EEE"));
        turnUser.put("content", parts);
        List<Map<String, Object>> messages = new ArrayList<>(List.of(turnUser));

        assertTrue(FileVisionService.appendVisionWarnings(
                messages, List.of("图片「shot.png」本地副本缺失，已跳过"), ANCHOR),
                "带图消息在重建阶段就已数组化，这条路径必须支持");
        assertEquals(2, parts.size(), "不得新增第三个块——独立块只活在内存，重建时读不到");
        assertTrue(String.valueOf(textBlock.get("text")).contains("图片处理警告"),
                "警告必须并入首个 text 块，才能随纯文本一起落库");
    }

    @Test
    @DisplayName("plainTextForDb：数组取首个 text 块、字符串原样、无 text 块回报 null")
    void plainTextForDbCoversBothShapes() {
        assertEquals("纯文本正文", FileVisionService.plainTextForDb("纯文本正文"));

        List<Object> parts = new ArrayList<>();
        Map<String, Object> textBlock = new HashMap<>();
        textBlock.put("type", "text");
        textBlock.put("text", ANCHOR);
        parts.add(textBlock);
        parts.add(imageBlock("data:image/png;base64,FFF"));
        assertEquals(ANCHOR, FileVisionService.plainTextForDb(parts),
                "数组形态应取首个 text 块的完整文本（图片块本来就不进库）");

        List<Object> imageOnly = new ArrayList<>(List.of(imageBlock("data:image/png;base64,GGG")));
        assertNull(FileVisionService.plainTextForDb(imageOnly),
                "没有 text 块时回报 null，调用方据此拒写而不是编一个内容");
    }

    @Test
    @DisplayName("闭环：数组形态追加警告后，取出的纯文本已含警告 → 回写 DB 即可与重建一致")
    void warningIsRecoverableFromDbText() {
        Map<String, Object> turnUser = new HashMap<>();
        turnUser.put("role", "user");
        List<Object> parts = new ArrayList<>();
        Map<String, Object> textBlock = new HashMap<>();
        textBlock.put("type", "text");
        textBlock.put("text", ANCHOR);
        parts.add(textBlock);
        parts.add(imageBlock("data:image/png;base64,HHH"));
        turnUser.put("content", parts);

        FileVisionService.appendVisionWarnings(
                new ArrayList<>(List.of(turnUser)), List.of("格式不支持"), ANCHOR);

        String dbText = FileVisionService.plainTextForDb(turnUser.get("content"));
        assertNotNull(dbText, "必须能取出可落库的纯文本");
        assertTrue(dbText.startsWith(ANCHOR), "原文前缀不变，锚点匹配依旧成立");
        assertTrue(dbText.contains("格式不支持"),
                "警告随纯文本一起回写 → 下一轮重建出的首个 text 块与内存逐字一致");
    }
}
