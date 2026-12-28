package com.example.agentdeepseek.tool.desktop;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 会话级"最近一次截图元素清单"注册表（screen_capture 写入 / desktop_control 读取）。
 *
 * <p>用途：让语义动作（click_element / set_value / focus_element）能用截图上的 {@code #N} 编号
 * 直接定位控件，而不必让模型重新描述名称——编号背后带着 AutomationId（最稳）+ 名称 + 类型 +
 * 物理矩形四重线索，脚本侧据此二次定位。</p>
 *
 * <ul>
 *   <li>过期：超过 {@link #TTL_MS} 视为失效（防止用陈旧截图的元素操作界面）。</li>
 *   <li>容量：{@link #MAX_ENTRIES} 上限，按插入顺序淘汰最旧会话条目（防极端多会话泄漏）。</li>
 *   <li>编号：对外 1-based（与图上"#N"徽标一致）；越界返回 null。</li>
 * </ul>
 */
@Component
public class DesktopElementRegistry {

    /**
     * 条目过期时间（毫秒）：30 分钟。
     *
     * <p>注意：截图基准 {@link CaptureContextRegistry} 的 TTL 已改为 5 分钟，本值（30 分钟）<b>不再</b>与它同值。
     * 这种不对称是安全的——放行判据 {@code DesktopElementCoverage.isCovered} 里还有「快照时间戳 &gt;= 基准时间戳」
     * 的比较，基准先过期就拿不到基准，旧快照不会被误放行。</p>
     */
    private static final long TTL_MS = 30 * 60 * 1000L;

    /** 容量上限（会话数） */
    private static final int MAX_ENTRIES = 200;

    /**
     * 一次截图 / 读树的元素快照。
     *
     * @param snapshotId        UIA 快照标识（仅 UIA 枚举时有值；OCR 兜底 / 未检测为空字符串）。
     *                          语义动作带着它 + 编号直引 worker 里保留的原生控件引用。
     * @param elements          元素清单（1-based 编号 = 下标+1）
     * @param capturedAtEpochMs 写入时间戳（毫秒；过期判定用）
     */
    public record ElementSnapshot(String snapshotId, List<DetectedElement> elements, long capturedAtEpochMs) {

        public ElementSnapshot {
            snapshotId = snapshotId == null ? "" : snapshotId;
            elements = elements == null ? List.of() : List.copyOf(elements);
        }
    }

    private final Map<Long, ElementSnapshot> snapshots = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, ElementSnapshot> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });

    /**
     * 记录会话最近一次截图的元素清单（覆盖旧值；空清单也会覆盖——表示"本次截图没识别到元素"，
     * 避免旧编号继续被误用）。
     */
    public void put(Long conversationId, List<DetectedElement> elements) {
        put(conversationId, "", elements);
    }

    /**
     * 记录会话最近一次截图 / 读树的元素快照（带 UIA 快照标识）。
     *
     * <p><b>为什么快照标识要写在这里</b>：worker 里保留的是「本次枚举出来的那些控件」的原生引用，
     * 编号只有配上同一个 snapshotId 才指向正确的控件。新的一次截图 / 读树会直接覆盖本会话的
     * 快照（旧编号连同旧 snapshotId 一起作废），语义动作拿着旧 snapshotId 会被 worker 报
     * {@code stale_snapshot}，不会误点到另一个同名控件。</p>
     */
    public void put(Long conversationId, String snapshotId, List<DetectedElement> elements) {
        if (conversationId == null) {
            return;
        }
        snapshots.put(conversationId, new ElementSnapshot(snapshotId, elements, System.currentTimeMillis()));
    }

    /**
     * 读取会话最近一次元素快照（过期/不存在返回 null）。
     */
    public ElementSnapshot get(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        ElementSnapshot snapshot = snapshots.get(conversationId);
        if (snapshot == null) {
            return null;
        }
        if (System.currentTimeMillis() - snapshot.capturedAtEpochMs() > TTL_MS) {
            snapshots.remove(conversationId);
            return null;
        }
        return snapshot;
    }

    /**
     * 读取当前元素快照的 UIA 快照标识（无快照 / 已过期 / 非 UIA 来源→ 空字符串）。
     *
     * <p>语义动作用它带着编号一起交给 worker 直引控件；空字符串时 worker 退回按名称打分匹配。</p>
     */
    public String snapshotIdOf(Long conversationId) {
        ElementSnapshot snapshot = get(conversationId);
        return snapshot == null ? "" : snapshot.snapshotId();
    }

    /**
     * 按图上编号取元素。
     *
     * @param conversationId 会话ID
     * @param number         1-based 编号（与"#N"徽标一致）
     * @return 元素；无快照/编号越界/已过期返回 null
     */
    public DetectedElement byNumber(Long conversationId, int number) {
        ElementSnapshot snapshot = get(conversationId);
        if (snapshot == null || number < 1 || number > snapshot.elements().size()) {
            return null;
        }
        return snapshot.elements().get(number - 1);
    }

    /**
     * 按名称在最近一次元素清单里查找（辅助：名称完全相等 &gt; 忽略大小写相等 &gt; 包含）。
     *
     * <p>注意：清单可能已过期或界面已变化，命中后仍由脚本侧用 AutomationId + 矩形做最终定位
     * （脚本定位失败会返回 not_found，不会误操作别的控件）。</p>
     *
     * @param conversationId 会话ID
     * @param name           元素名称（空/空白返回空列表）
     * @param type           控件类型过滤（空表示不过滤）
     * @return 候选列表（已按匹配强度排序；无快照/无匹配返回空列表）
     */
    public List<DetectedElement> byName(Long conversationId, String name, String type) {
        ElementSnapshot snapshot = get(conversationId);
        if (snapshot == null || name == null || name.isBlank()) {
            return List.of();
        }
        String wanted = name.trim();
        String wantedType = type == null ? "" : type.trim();
        List<DetectedElement> exact = new ArrayList<>();
        List<DetectedElement> ignoreCase = new ArrayList<>();
        List<DetectedElement> contains = new ArrayList<>();
        for (DetectedElement element : snapshot.elements()) {
            if (!wantedType.isEmpty() && !wantedType.equalsIgnoreCase(element.type())) {
                continue;
            }
            String elementName = element.name() == null ? "" : element.name();
            if (elementName.equals(wanted)) {
                exact.add(element);
            } else if (elementName.equalsIgnoreCase(wanted)) {
                ignoreCase.add(element);
            } else if (!elementName.isBlank() && elementName.toLowerCase(Locale.ROOT)
                    .contains(wanted.toLowerCase(Locale.ROOT))) {
                contains.add(element);
            }
        }
        List<DetectedElement> result = new ArrayList<>(exact.size() + ignoreCase.size() + contains.size());
        result.addAll(exact);
        result.addAll(ignoreCase);
        result.addAll(contains);
        return result;
    }

    /** 移除会话元素快照（会话删除等场景可选调用） */
    public void remove(Long conversationId) {
        if (conversationId != null) {
            snapshots.remove(conversationId);
        }
    }
}
