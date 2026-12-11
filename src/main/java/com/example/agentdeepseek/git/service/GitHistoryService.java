package com.example.agentdeepseek.git.service;

import java.util.List;
import java.util.Map;

/**
 * Git 历史与文件还原服务（批次 5b-2）。
 *
 * <p>涵盖三类会「改动工作区 / 提交历史」的操作，它们的共同点是<b>都不可逆或难以撤销</b>，
 * 所以防护逻辑集中在这里：</p>
 * <ul>
 *   <li>{@link #reset} 必须显式 {@code confirm=true} 才执行 {@code --hard}；</li>
 *   <li>{@link #restoreFile} 会丢弃未暂存改动，需要明确的 file 或 all；</li>
 *   <li>{@link #unstage} 只移出暂存区、保留工作区改动（与 restore 语义不同，不能混用）。</li>
 * </ul>
 */
public interface GitHistoryService {

    /** 回退提交：mode 为 soft / mixed / hard；hard 必须 confirm=true */
    Map<String, Object> reset(String projectRoot, String mode, String target, boolean confirm);

    /** 撤销指定提交；冲突时把 git 输出改写成可操作提示 */
    Map<String, Object> revert(String projectRoot, String commit, boolean noCommit);

    /** 取消暂存（保留工作区改动） */
    Map<String, Object> unstage(String projectRoot, List<String> files, boolean all);

    /** 初始化仓库（可选设置 remote 与保存 Token） */
    Map<String, Object> initRepo(String projectRoot, String remoteUrl, String token);

    /** 还原未暂存改动（file 或 all）；会丢弃工作区修改 */
    Map<String, Object> restoreFile(String projectRoot, String file, boolean all);

    /** 读取文件在 HEAD 提交中的内容 */
    Map<String, Object> showFile(String projectRoot, String file);

    /** 按 hunk 还原文件改动（git apply --reverse） */
    Map<String, Object> restoreHunks(String projectRoot, String file, String hunks);
}