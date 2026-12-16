package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * batch5 观测字段（值 / 焦点 / 选中 / 展开 / 层级）的解析测试。
 *
 * <p>这些字段是「模型判断控件当前状态」的唯一来源，解析错了不会报错、只会让模型拿到错的状态：
 * 把「无选中能力」误判成「未选中」、把「有值」误判成「空」，模型就会重复输入或跳过清空。</p>
 */
class DeskElementObservationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("batch5 字段：val/focused/sel/exp/depth 正常解析")
    void parsesBatch5ObservationFields() throws Exception {
        String json = "{\"elements\":[{"
                + "\"name\":\"搜索框\",\"type\":\"Edit\",\"x\":10,\"y\":20,\"w\":200,\"h\":30,"
                + "\"enabled\":true,\"aid\":\"searchBox\",\"caps\":\"value\","
                + "\"val\":\"hello world\",\"focused\":true,\"sel\":null,\"exp\":null,\"depth\":2}]}";

        List<DetectedElement> list = UiaElementDetector.parseElements(MAPPER.readTree(json));
        assertEquals(1, list.size());
        DetectedElement el = list.get(0);
        assertEquals("hello world", el.value(), "应读出控件当前文本值");
        assertTrue(el.focused(), "应读出焦点状态");
        assertTrue(el.hasValue(), "有值 → hasValue() 为 true");
        assertEquals(2, el.depth(), "应读出层级深度");
        assertNull(el.selected(), "无选中能力的控件 sel 应为 null，不能当成未选中");
        assertNull(el.expanded(), "无展开能力的控件 exp 应为 null");
    }

    @Test
    @DisplayName("batch5 字段缺失时取默认值（旧脚本输出照样能解析）")
    void toleratesLegacyOutputWithoutBatch5Fields() throws Exception {
        String json = "{\"elements\":[{"
                + "\"name\":\"保存\",\"type\":\"Button\",\"x\":0,\"y\":0,\"w\":80,\"h\":30,"
                + "\"enabled\":true,\"aid\":\"btnSave\",\"caps\":\"invoke\"}]}";

        DetectedElement el = UiaElementDetector.parseElements(MAPPER.readTree(json)).get(0);
        assertEquals("", el.value(), "旧输出无 val → 空串");
        assertFalse(el.focused(), "旧输出无 focused → false");
        assertNull(el.selected(), "旧输出无 sel → null");
        assertNull(el.expanded(), "旧输出无 exp → null");
        assertEquals(0, el.depth(), "旧输出无 depth → 0");
        assertFalse(el.hasValue(), "空值不算有值");
    }

    @Test
    @DisplayName("选中/展开有明确布尔或状态值时正确解析")
    void parsesSelectedAndExpandedStates() throws Exception {
        String json = "{\"elements\":[{"
                + "\"name\":\"选项A\",\"type\":\"CheckBox\",\"x\":0,\"y\":0,\"w\":20,\"h\":20,"
                + "\"enabled\":true,\"aid\":\"\",\"caps\":\"toggle,select\","
                + "\"val\":\"\",\"focused\":false,\"sel\":true,\"exp\":\"expanded\",\"depth\":1}]}";

        DetectedElement el = UiaElementDetector.parseElements(MAPPER.readTree(json)).get(0);
        assertEquals(Boolean.TRUE, el.selected(), "sel=true → 已选中");
        assertEquals(DetectedElement.EXPANDED, el.expanded(), "exp=expanded → 已展开");
    }

    @Test
    @DisplayName("sel=false 与 sel=null 必须区分（未选中 ≠ 无此能力）")
    void distinguishesFalseFromNull() throws Exception {
        String json = "{\"elements\":[{"
                + "\"name\":\"选项B\",\"type\":\"ListItem\",\"x\":0,\"y\":0,\"w\":20,\"h\":20,"
                + "\"enabled\":true,\"aid\":\"\",\"caps\":\"select\",\"sel\":false}]}";

        DetectedElement el = UiaElementDetector.parseElements(MAPPER.readTree(json)).get(0);
        assertEquals(Boolean.FALSE, el.selected(), "sel=false → 未选中（不是 null）");
        assertTrue(el.selected() != null, "明确给了 false 就不该返回 null");
    }
}
