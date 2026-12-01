package com.example.agentdeepseek.tool.desktop;

import java.awt.Rectangle;

/**
 * 桌面 UI 元素检测器（SoM 编号 + 语义能力探测的数据源）。
 *
 * <p>实现约定：<b>绝不抛异常、绝不阻断截图主链</b>——其他平台 / 环境不支持 / 任何失败场景一律
 * 返回带状态的 {@link ElementDetectionResult}（元素清单为空），由调用方据 {@code status}
 * 决定是否向模型明说"当前处于坐标估算降级模式"。</p>
 *
 * <p>坐标契约：{@code physicalRegion} 入参与返回元素均为<b>物理像素</b>坐标系（与 Robot 截图链一致，
 * 无需任何换算）；返回值只包含"与传入区域相交"的元素。</p>
 */
public interface DesktopElementDetector {

    /**
     * 检测指定物理区域内可交互 UI 元素。
     *
     * @param physicalRegion 目标区域（截图的物理矩形 target；x/y 可为负值/多屏合并区域）
     * @return 检测结果（含元素清单、诊断计数与状态；不可为 null）
     */
    ElementDetectionResult detect(Rectangle physicalRegion);
}
