package com.example.agentdeepseek.tool;

/**
 * 工具状态判据自检（main 自检，配合 scripts/run-selfchecks.cjs 运行）
 * ----------------------------------------------------------------------------
 * 校验 {@link ToolExecutor#deriveStatus(String)} / {@link ToolExecutor#isBusinessError(String)}
 * 对真实工具结果文本的判定（2026-12-07 工具渲染改造）：
 *
 *   1. 成功输出以【】开头（任务台账 / 项目记录 / 模块结构 / 最终答复 / MCP 空结果 / 技能详情）
 *      不得判失败；
 *   2. 失败标题（匹配失败 / 格式不支持 / 双层「错误类型」）必须判失败；
 *   3. 命令按退出码判（输出含 error 字样但退出码 0 = 成功；看日志里的服务退出码不算失败）；
 *   4. ❌ / 错误： / 工具执行异常: 必须判失败；
 *   5. 权限拒绝 / 任务取消判 cancelled。
 *
 * 运行：
 *   mvn -q test-compile -DskipFrontend=true
 *   mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DskipFrontend=true
 *   node scripts/run-selfchecks.cjs ToolStatusCheck
 */
public class ToolStatusCheck {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) {
        check("任务台账（成功）", "【任务台账】本工作目录进行中的任务（自动维护，供跨会话恢复）：\n- [ ] T1 x", "success");
        check("项目记录（成功）", "【项目记录】本工作目录已沉淀 15 个模块：build-test、tool-render", "success");
        check("模块结构（成功）", "【模块结构】\n  - demo (root)\n【依赖列表】\n  - spring-boot", "success");
        check("最终答复（成功）", "【最终答复】已完成重构。\n【工具轨迹摘要】12 次调用", "success");
        check("MCP 空结果（成功）", "【MCP-GitHub】工具 create_issue 执行完成，无返回内容", "success");
        check("技能详情（成功）", "【技能详情】发版提交流程 (ID:23)\n【使用说明】…", "success");

        check("匹配失败", "【匹配失败】在文件中未找到 old_text 的精确匹配。", "error");
        check("格式不支持", "【格式不支持】.xls 是老版本格式，请先另存为 .xlsx", "error");
        check("双层错误类型", "【错误类型】【参数错误】缺少动作定义：请使用 actions 数组", "error");
        check("工具执行异常", "工具执行异常: Connection reset", "error");
        check("工具调用失败", "工具调用失败: boom", "error");
        check("工具参数解析失败", "工具参数解析失败: Unexpected token", "error");
        check("git 推送被拒", "❌ 推送被拒绝：远程仓库有更新的提交，请先 pull。", "error");
        check("授权拒绝", "错误：工具 \"x\" 不在当前智能体的授权工具列表内，已拒绝执行。", "error");

        check("权限拒绝（取消）", "操作未获批准，已取消", "cancelled");
        check("桌面任务取消", "⛔ 任务已取消：已执行 1/3 个动作后停止。", "cancelled");

        check("命令退出码 0（输出含 error）",
                "执行命令：npm run build\n工作目录：C:\\work\\demo\n────────────────────────────────────────\n"
                        + "退出码：0\n耗时：3.2 秒\nerror: some warning", "success");
        check("命令退出码 1",
                "执行命令：npm run build\n工作目录：C:\\work\\demo\n────────────────────────────────────────\n"
                        + "退出码：1\n耗时：2.0 秒\nFailed to compile", "error");
        check("看日志里的服务退出码（不算失败）",
                "服务 #3 输出：\n应用已停止\n（服务已结束，退出码: 5）", "success");

        check("空内容", "", "success");

        System.out.println();
        System.out.println("结果：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void check(String name, String content, String expected) {
        String actual = ToolExecutor.deriveStatus(content);
        if (expected.equals(actual)) {
            pass++;
            System.out.println("PASS  " + name);
        } else {
            fail++;
            System.out.println("FAIL  " + name + " — 期望 " + expected + "，实际 " + actual);
        }
    }
}
