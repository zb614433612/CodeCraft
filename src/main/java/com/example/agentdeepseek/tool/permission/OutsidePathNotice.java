package com.example.agentdeepseek.tool.permission;

import com.example.agentdeepseek.util.ProjectRootContext;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 项目外路径的可见标注（写类工具的统一入口，2026-12-06）。
 *
 * <p><b>为什么只标注、不拦截</b>：本产品是单机通用 Agent，工作目录是给模型的参考项目目录，
 * 不是操作边界。用户会说「改一下桌面的 xxx」「把 D 盘那个仓库的配置调一下」，拦截这些请求
 * 与产品定位冲突；而逐个入口补权限既挡不住（命令工具可以 cd 过去），又制造了「时灵时不灵」的
 * 体验。</p>
 *
 * <p><b>那为什么还要标注</b>：写类操作有破坏性，且工具结果会进入对话历史与模型上下文。
 * 标注让用户和模型都能意识到「这次改动发生在项目外」——模型路径误判时更容易被发现，
 * 用户事后回看也有据可查。读类操作不标注：读没有破坏性，每轮都加一行提示只会变成噪声。</p>
 *
 * <p><b>与删除的分工</b>：删除不走这里。项目外删除已强制走系统回收站（见
 * {@link com.example.agentdeepseek.tool.permission.DeleteBoundary}），那是可恢复性保证，
 * 比一行文本提示更强。</p>
 */
public final class OutsidePathNotice {

    private OutsidePathNotice() {
    }

    /**
     * 主入口：项目根从当前会话上下文取。
     *
     * @param result 工具原本的成功结果
     * @param target 实际写入的目标路径
     * @return 目标在项目外时追加一行醒目标注；取不到根或解析异常时原样返回
     */
    public static String append(String result, Path target) {
        try {
            String rootStr = ProjectRootContext.get();
            Path root = (rootStr == null || rootStr.isBlank()) ? null : Paths.get(rootStr);
            return append(result, target, root);
        } catch (Exception e) {
            // 路径解析异常不影响主结果：标注是附加信息，绝不能因为它失败而让成功的操作看起来失败
            return result;
        }
    }

    /**
     * 纯逻辑版本（供自检程序注入固定项目根，避免依赖运行机器的实际目录）。
     *
     * <p>比较用绝对路径 + 归一化后的前缀：目标与根都先转绝对路径，避免相对路径比较时
     * 「../x」这类写法误判。</p>
     */
    public static String append(String result, Path target, Path root) {
        if (root == null || target == null) {
            return result;
        }
        Path absTarget = target.normalize().toAbsolutePath();
        if (absTarget.startsWith(root.normalize().toAbsolutePath())) {
            return result;
        }
        return result + "\n\n⚠️ 项目外操作：" + absTarget
                + "\n（该文件不在当前项目根目录内，也不会创建代码快照——本次改动无法通过回滚恢复；"
                + "若非用户明确要求，请确认路径是否正确）";
    }
}
