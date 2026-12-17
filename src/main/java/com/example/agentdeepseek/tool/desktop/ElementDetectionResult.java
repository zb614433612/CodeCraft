package com.example.agentdeepseek.tool.desktop;

import java.util.List;

/**
 * 一次 UI 元素检测的结果（含诊断信息，用于"识别不到时明说原因"）。
 *
 * <p>为什么要带状态：{@link DetectedElement} 清单为空有两种完全不同的含义——</p>
 * <ul>
 *   <li>{@link Status#EMPTY}：脚本跑通了，但界面上确实没有任何可识别控件（自绘界面 / 游戏 /
 *       以管理员权限运行的程序）。此时坐标只能靠肉眼估读，必须明确告知模型改用放大截图慢慢来。</li>
 *   <li>{@link Status#FAILED} / {@link Status#UNSUPPORTED}：检测链路本身没跑起来（超时、脚本缺失、
 *       非 Windows 等）。此时应提示"检测不可用"，而不是让模型误以为"界面就是空的"。</li>
 * </ul>
 *
 * @param elements 检测到的元素清单（可能为空；不可为 null）
 * @param total    UIA 枚举到的元素总数（诊断用；0 且 status=EMPTY 说明整棵树都是空的）
 * @param matched  通过过滤的元素数（可能大于 elements.size——被上限截断）
 * @param capped   是否因单次上限被截断（true 时提示"清单不全，可能有更靠后的元素"）
 * @param status   检测状态
 * @param detail   失败/降级的具体原因（供日志与提示文案；成功时为空字符串）
 * @param snapshotId UIA 快照标识（语义动作用它直引本次枚举保留下来的控件引用；
 *                   OCR 兜底 / 失败 / 非 Windows 时为空字符串）
 * @param unreadable 枚举到了但读不到属性的元素数（扫描中消失 / provider 拒读）。
 *                   > 0 时文档里要明说，不能让调用方以为看到的树是完整的
 */
public record ElementDetectionResult(
        List<DetectedElement> elements,
        int total,
        int matched,
        boolean capped,
        Status status,
        String detail,
        String snapshotId,
        int unreadable
) {

    /** 检测状态 */
    public enum Status {
        /** 识别到元素 */
        OK,
        /** 链路正常但界面无可识别元素（自绘界面 / 提权进程 / 纯图片界面） */
        EMPTY,
        /** 当前平台不支持（非 Windows） */
        UNSUPPORTED,
        /** 检测链路失败（脚本缺失 / 超时 / 解析失败） */
        FAILED
    }

    public ElementDetectionResult {
        elements = elements == null ? List.of() : List.copyOf(elements);
        detail = detail == null ? "" : detail;
        snapshotId = snapshotId == null ? "" : snapshotId;
    }

    /** 是否识别到了元素 */
    public boolean hasElements() {
        return !elements.isEmpty();
    }

    /** 当前是否处于"只能靠坐标猜"的降级状态（需要向调用方明说） */
    public boolean isDegraded() {
        return status != Status.OK;
    }

    /** 平台不支持（非 Windows） */
    public static ElementDetectionResult unsupported(String detail) {
        return new ElementDetectionResult(List.of(), 0, 0, false, Status.UNSUPPORTED, detail, "", 0);
    }

    /** 链路失败 */
    public static ElementDetectionResult failed(String detail) {
        return new ElementDetectionResult(List.of(), 0, 0, false, Status.FAILED, detail, "", 0);
    }

    /** 成功（元素为空时自动判定为 EMPTY；无快照标识） */
    public static ElementDetectionResult of(List<DetectedElement> elements, int total, int matched,
                                            boolean capped, String detail) {
        return of(elements, total, matched, capped, detail, "", 0);
    }

    /** 成功（带 UIA 快照标识；元素为空时自动判定为 EMPTY） */
    public static ElementDetectionResult of(List<DetectedElement> elements, int total, int matched,
                                            boolean capped, String detail, String snapshotId) {
        return of(elements, total, matched, capped, detail, snapshotId, 0);
    }

    /** 成功（带 UIA 快照标识 + 不可读元素计数；元素为空时自动判定为 EMPTY） */
    public static ElementDetectionResult of(List<DetectedElement> elements, int total, int matched,
                                            boolean capped, String detail, String snapshotId, int unreadable) {
        boolean hasAny = elements != null && !elements.isEmpty();
        return new ElementDetectionResult(elements, total, matched, capped,
                hasAny ? Status.OK : Status.EMPTY, detail, snapshotId, Math.max(0, unreadable));
    }
}
