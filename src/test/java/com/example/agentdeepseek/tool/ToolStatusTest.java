package com.example.agentdeepseek.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * 工具状态判据测试（批次 11d：由 main 自检转为 JUnit）。
 * ----------------------------------------------------------------------------
 * 校验 {@link ToolExecutor#deriveStatus(String)} 对真实工具结果文本的判定
 * （2026-12-07 工具渲染改造）：
 *
 *   1. 成功输出以【】开头（任务台账 / 项目记录 / 模块结构 / 最终答复 / MCP 空结果 / 技能详情）
 *      不得判失败；
 *   2. 失败标题（匹配失败 / 格式不支持 / 双层「错误类型」）必须判失败；
 *   3. 命令按退出码判（输出含 error 字样但退出码 0 = 成功；看日志里的服务退出码不算失败）；
 *   4. ❌ / 错误： / 工具执行异常: 必须判失败；
 *   5. 权限拒绝 / 任务取消判 cancelled。
 *
 * <p><b>类名必须带 Test 后缀</b>：surefire 默认只跑 {@code *Test / Test* / *Tests / *TestCase}，
 * 原名 {@code ToolStatusCheck} 不符合包含模式，全量跑时会被静默跳过（只有 {@code -Dtest=}
 * 强制指定才执行）。转 JUnit 时凡是不带 Test 后缀的自检类都要一并改名。</p>
 */
class ToolStatusTest {

    /** 一条判定用例：输入文本 + 期望状态 */
    private record Case(String name, String content, String expected) {
    }

    @TestFactory
    @DisplayName("工具结果文本 → 状态判定")
    Stream<DynamicTest> deriveStatusCases() {
        List<Case> cases = List.of(
                // ---- 成功：以【】开头的各情形 ----
                new Case("任务台账（成功）",
                        "【任务台账】本工作目录进行中的任务（自动维护，供跨会话恢复）：\n- [ ] T1 x", "success"),
                new Case("项目记录（成功）",
                        "【项目记录】本工作目录已沉淀 15 个模块：build-test、tool-render", "success"),
                new Case("模块结构（成功）",
                        "【模块结构】\n  - demo (root)\n【依赖列表】\n  - spring-boot", "success"),
                new Case("最终答复（成功）",
                        "【最终答复】已完成重构。\n【工具轨迹摘要】12 次调用", "success"),
                new Case("MCP 空结果（成功）",
                        "【MCP-GitHub】工具 create_issue 执行完成，无返回内容", "success"),
                new Case("技能详情（成功）",
                        "【技能详情】发版提交流程 (ID:23)\n【使用说明】…", "success"),

                // ---- 失败标题 ----
                new Case("匹配失败",
                        "【匹配失败】在文件中未找到 old_text 的精确匹配。", "error"),
                new Case("格式不支持",
                        "【格式不支持】.xls 是老版本格式，请先另存为 .xlsx", "error"),
                new Case("双层错误类型",
                        "【错误类型】【参数错误】缺少动作定义：请使用 actions 数组", "error"),

                // ---- 异常/失败前缀 ----
                new Case("工具执行异常",
                        "工具执行异常: Connection reset", "error"),
                new Case("工具调用失败",
                        "工具调用失败: boom", "error"),
                new Case("工具参数解析失败",
                        "工具参数解析失败: Unexpected token", "error"),
                new Case("git 推送被拒",
                        "❌ 推送被拒绝：远程仓库有更新的提交，请先 pull。", "error"),
                new Case("授权拒绝",
                        "错误：工具 \"x\" 不在当前智能体的授权工具列表内，已拒绝执行。", "error"),

                // ---- 取消 ----
                new Case("权限拒绝（取消）",
                        "操作未获批准，已取消", "cancelled"),
                new Case("桌面任务取消",
                        "⛔ 任务已取消：已执行 1/3 个动作后停止。", "cancelled"),

                // ---- 命令按退出码判 ----
                new Case("命令退出码 0（输出含 error）",
                        "执行命令：npm run build\n工作目录：C:\\work\\demo\n────────────────────────────────────────\n"
                                + "退出码：0\n耗时：3.2 秒\nerror: some warning", "success"),
                new Case("命令退出码 1",
                        "执行命令：npm run build\n工作目录：C:\\work\\demo\n────────────────────────────────────────\n"
                                + "退出码：1\n耗时：2.0 秒\nFailed to compile", "error"),
                new Case("看日志里的服务退出码（不算失败）",
                        "服务 #3 输出：\n应用已停止\n（服务已结束，退出码: 5）", "success"),

                // ---- 空内容 ----
                new Case("空内容", "", "success")
        );

        return cases.stream().map(c -> dynamicTest(c.name(), () -> {
            String actual = ToolExecutor.deriveStatus(c.content());
            assertEquals(c.expected(), actual, c.name() + " 的判定结果不符合预期");
        }));
    }
}
