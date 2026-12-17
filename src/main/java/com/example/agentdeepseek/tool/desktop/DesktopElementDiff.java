package com.example.agentdeepseek.tool.desktop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 两次元素清单的差量比较（增量读树用）。
 *
 * <p><b>为什么需要它</b>：同一窗口连续读树时，模型常常只关心「刚才那一下有没有让界面变化」——
 * 弹窗出来了没有、列表多了几行、输入框里的值变没变。每次都把整个【元素清单】重看一遍既烧
 * token 又容易漏掉真正的变化；这里把两次清单对齐后只报 <b>+ 新增 / ~ 变化 / - 消失</b>。</p>
 *
 * <p><b>对齐规则</b>：有 AutomationId 的按 AutomationId 对齐；没有的按「类型 + 名称」对齐。
 * 同一 key 出现多次时按出现顺序一一配对（列表里常常有很多同名的 ListItem）。</p>
 *
 * <p>这是纯函数（不碰系统状态），所有输入都允许为 null / 空。</p>
 */
public final class DesktopElementDiff {

    /** 输出最多列多少条明细（避免一份差量吃掉整轮上下文） */
    private static final int MAX_LINES = 24;

    /** 差量结果 */
    public record Result(int added, int changed, int removed, String text) {

        public boolean isEmpty() {
            return added == 0 && changed == 0 && removed == 0;
        }
    }

    private DesktopElementDiff() {
    }

    /**
     * 比较两次元素清单。
     *
     * @param previous 上一次的清单（null / 空表示没有基线 → 返回空文本）
     * @param current  本次的清单
     * @return 差量结果（{@link Result#text()} 为空字符串表示没有变化或没有基线）
     */
    public static Result diff(List<DetectedElement> previous, List<DetectedElement> current) {
        if (previous == null || previous.isEmpty() || current == null) {
            return new Result(0, 0, 0, "");
        }
        Map<String, List<DetectedElement>> previousBuckets = bucket(previous);
        List<String> added = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<DetectedElement> removedElements = new ArrayList<>();
        int index = 0;
        for (DetectedElement element : current) {
            index++;
            String key = keyOf(element);
            List<DetectedElement> bucket = previousBuckets.get(key);
            if (bucket == null || bucket.isEmpty()) {
                added.add("  + #" + index + describe(element));
                continue;
            }
            DetectedElement before = bucket.remove(0);
            String changes = describeChanges(before, element);
            if (!changes.isEmpty()) {
                changed.add("  ~ #" + index + describe(element) + "：" + changes);
            }
        }
        for (List<DetectedElement> bucket : previousBuckets.values()) {
            for (DetectedElement leftover : bucket) {
                removedElements.add(leftover);
            }
        }
        for (DetectedElement gone : removedElements) {
            removed.add("  - " + describe(gone) + "（上次在 (" + gone.centerX() + ", " + gone.centerY() + ")）");
        }
        if (added.isEmpty() && changed.isEmpty() && removed.isEmpty()) {
            return new Result(0, 0, 0, "");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("\n· 【元素变化】相对上一次清单：+").append(added.size()).append(" 新增 / ~")
                .append(changed.size()).append(" 变化 / -").append(removed.size()).append(" 消失")
                .append("（只列变化项；未列出的元素没有变）。编号是本次清单里的新编号。");
        List<String> lines = new ArrayList<>();
        lines.addAll(added);
        lines.addAll(changed);
        lines.addAll(removed);
        int emitted = 0;
        for (String line : lines) {
            if (emitted >= MAX_LINES) {
                sb.append("\n  …（还有 ").append(lines.size() - emitted).append(" 条未列出）");
                break;
            }
            sb.append("\n").append(line);
            emitted++;
        }
        return new Result(added.size(), changed.size(), removed.size(), sb.toString());
    }

    /** 元素的对齐键：优先 AutomationId（稳定），其次「类型 + 名称」 */
    static String keyOf(DetectedElement element) {
        String aid = element.automationId() == null ? "" : element.automationId().trim();
        if (!aid.isEmpty()) {
            return "aid:" + aid;
        }
        return "np:" + nz(element.type()) + ":" + nz(element.name());
    }

    private static Map<String, List<DetectedElement>> bucket(List<DetectedElement> elements) {
        Map<String, List<DetectedElement>> buckets = new LinkedHashMap<>();
        for (DetectedElement element : elements) {
            buckets.computeIfAbsent(keyOf(element), key -> new ArrayList<>()).add(element);
        }
        return buckets;
    }

    /** 「名称」(类型) */
    private static String describe(DetectedElement element) {
        String name = nz(element.name()).isBlank() ? "（无名）" : element.name();
        String type = nz(element.type()).isBlank() ? "Unknown" : element.type();
        return "「" + name + "」(" + type + ")";
    }

    /** 两个同键元素的字段差异（空串 = 完全一样） */
    static String describeChanges(DetectedElement a, DetectedElement b) {
        List<String> parts = new ArrayList<>();
        if (!Objects.equals(a.name(), b.name())) {
            parts.add("名称 \"" + nz(a.name()) + "\" → \"" + nz(b.name()) + "\"");
        }
        if (!Objects.equals(a.value(), b.value())) {
            parts.add("值 \"" + truncate(a.value()) + "\" → \"" + truncate(b.value()) + "\"");
        }
        if (a.focused() != b.focused()) {
            parts.add("焦点 " + a.focused() + " → " + b.focused());
        }
        if (!Objects.equals(a.selected(), b.selected())) {
            parts.add("选中 " + a.selected() + " → " + b.selected());
        }
        if (!Objects.equals(a.expanded(), b.expanded())) {
            parts.add("展开 " + a.expanded() + " → " + b.expanded());
        }
        if (a.enabled() != b.enabled()) {
            parts.add("可用 " + a.enabled() + " → " + b.enabled());
        }
        if (!Objects.equals(a.capabilities(), b.capabilities())) {
            parts.add("能力 \"" + nz(a.capabilities()) + "\" → \"" + nz(b.capabilities()) + "\"");
        }
        if (a.x() != b.x() || a.y() != b.y()) {
            parts.add("位置 (" + a.x() + "," + a.y() + ") → (" + b.x() + "," + b.y() + ")");
        }
        if (a.width() != b.width() || a.height() != b.height()) {
            parts.add("尺寸 " + a.width() + "x" + a.height() + " → " + b.width() + "x" + b.height());
        }
        return String.join("；", parts);
    }

    private static String truncate(String value) {
        String text = nz(value).replaceAll("[\\r\\n\\t]+", " ");
        return text.length() > 24 ? text.substring(0, 24) + "…" : text;
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}
