package com.example.agentdeepseek.tool.permission;

import java.lang.annotation.*;

/**
 * 三层权限防护注解，标记在 Tool 实现类上。
 *
 * <pre>
 * 层面一（数据影响）：manual 模式下 affectsData=true 的工具执行前弹窗授权
 * 层面二（路径穿透）：manual 模式下 isPathSensitive=true 且路径超出项目根目录时弹窗授权
 * 层面三（高危操作）：auto 模式下 highRisk=true 的工具也需弹窗授权
 * </pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ToolPermission {

    /** 操作分类 */
    OperationCategory category() default OperationCategory.READ;

    /**
     * 层面一：是否会影响到数据/代码
     * true → manual 模式下需要用户授权
     */
    boolean affectsData() default false;

    /**
     * 层面二：是否涉及文件路径（可能跨项目目录）
     * true → manual 模式下检查路径是否超出项目根目录
     */
    boolean isPathSensitive() default false;

    /**
     * 层面三：是否为高危操作
     * true → auto 模式下也需要用户授权
     */
    boolean highRisk() default false;

    /**
     * 是否直接改写文件内容（2026-12-06 新增）。
     *
     * <p>true → 执行前创建代码快照、执行后计算 diff 统计，也就是「改坏了能回滚」的前提。
     * 凡是会落盘改写文件内容的工具都必须标 true。</p>
     *
     * <p><b>为什么用注解而不是按工具名判断</b>：此前 ToolExecutor 里写死了
     * {@code "file_writer".equals(toolName)}，于是 word_edit / excel_edit 修改
     * .docx / .xlsx 时既不建快照也不做 diff —— 用户改坏了发现没有快照可回，
     * 而工具描述里明明承诺了「每次文件修改前自动创建快照」。漏标不会报错，
     * 只会静默失去回滚能力；写在工具自己身上，新增工具时才不容易忘。</p>
     */
    boolean modifiesFiles() default false;

    /** 描述（用于审批弹窗的文案） */
    String description() default "";
}
