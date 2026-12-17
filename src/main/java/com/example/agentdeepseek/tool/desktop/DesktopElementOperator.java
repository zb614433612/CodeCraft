package com.example.agentdeepseek.tool.desktop;

/**
 * 桌面控件"免坐标语义操作"执行器。
 *
 * <p>实现约定：<b>绝不抛异常</b>——所有失败场景返回 {@link ElementOperationResult}（含失败短码），
 * 由 desktop_control 转成对模型有指导意义的中文提示（"该控件不支持程序化触发，请改用坐标点击"）。</p>
 *
 * <p>动作语义（由实现映射到平台能力）：</p>
 * <ul>
 *   <li>{@code click} —— 触发控件（优先 invoke，依次回退 select / toggle / expand）</li>
 *   <li>{@code setvalue} —— 直接写入文本值（输入框/下拉框）</li>
 *   <li>{@code focus} —— 聚焦控件（不触发任何动作）</li>
 * </ul>
 */
public interface DesktopElementOperator {

    /** 动作：触发控件（最接近"点一下"） */
    String ACTION_CLICK = "click";

    /** 动作：直接写入文本值 */
    String ACTION_SET_VALUE = "setvalue";

    /** 动作：聚焦 */
    String ACTION_FOCUS = "focus";

    /** 动作：滚动到可见（ScrollItemPattern.ScrollIntoView） */
    String ACTION_SCROLL_INTO_VIEW = "scrollintoview";

    /**
     * 对指定元素执行语义操作。
     *
     * @param action  动作（{@link #ACTION_CLICK} / {@link #ACTION_SET_VALUE} / {@link #ACTION_FOCUS}）
     * @param element 目标元素（截图时登记的线索：名称 + 类型 + AutomationId + 物理矩形）
     * @param value   写入值（仅 {@link #ACTION_SET_VALUE} 使用；其余传 null）
     * @return 操作结果（不可为 null）
     */
    ElementOperationResult perform(String action, DetectedElement element, String value);

    /**
     * 快照直引版语义操作：带上截图 / 读树产生的 {@code snapshotId} 与元素编号，
     * 由平台 worker 直接用保留的原生控件引用触发（不再重新扫描树、不靠名称打分，
     * 也不会因同名控件而点错）。
     *
     * <p>默认实现忽略快照信息，退回按元素线索匹配（供尚未支持快照的实现 / 测试假对象沿用）。</p>
     *
     * @param action        动作（{@link #ACTION_CLICK} / {@link #ACTION_SET_VALUE} / {@link #ACTION_FOCUS}）
     * @param element       目标元素线索（与快照编号对应的那条记录）
     * @param value         写入值（仅 {@link #ACTION_SET_VALUE} 使用；其余传 null）
     * @param snapshotId    UIA 快照标识（空字符串 = 无快照，退回按线索匹配）
     * @param elementNumber 1-based 元素编号（与截图【元素清单】的 #N 一致；≤ 0 表示未知）
     * @return 操作结果（不可为 null）
     */
    default ElementOperationResult perform(String action, DetectedElement element, String value,
                                          String snapshotId, int elementNumber) {
        return perform(action, element, value);
    }
}
