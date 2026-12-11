package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitWorkspaceService;
import com.example.agentdeepseek.git.support.GitAuthStore;
import com.example.agentdeepseek.git.support.GitCommandExecutor;
import com.example.agentdeepseek.git.support.GitResults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Git 工作区与提交流程服务实现（批次 5b：从 {@code GitController} 原样搬出，行为不变）。
 *
 * <p>搬迁时只做三件事：把 {@code gitExecutor.execute(...)} 的调用点保持不变、
 * 把「结果封装」统一走 {@link GitResults}、把两类变更收集（已跟踪 / 未跟踪）收成私有方法。
 * 所有命令参数、过滤规则、日志文案均与搬迁前逐字一致 —— 这类代码的行为差异肉眼难辨，
 * 所以宁可不「顺手优化」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitWorkspaceServiceImpl implements GitWorkspaceService {

    private final GitCommandExecutor gitExecutor;
    private final GitAuthStore gitAuthStore;

    @Override
    public Map<String, Object> status(String projectRoot) {
        Map<String, Object> result = new LinkedHashMap<>();

        // 检查是否是 git 仓库
        GitCommandExecutor.GitResult gitCheck = gitExecutor.execute(projectRoot, "rev-parse", "--is-inside-work-tree");
        if (!gitCheck.success()) {
            result.put("isRepo", false);
            result.put("error", "不是 git 仓库");
            return result;
        }

        result.put("isRepo", true);

        // 当前分支
        GitCommandExecutor.GitResult branchResult = gitExecutor.execute(projectRoot, "rev-parse", "--abbrev-ref", "HEAD");
        result.put("branch", branchResult.success() ? branchResult.output().trim() : "未知");

        /*
          ===== 变更文件列表 =====
          两步：
            1. git diff --name-only HEAD → 已跟踪文件的真正内容差异
               （忽略纯换行符差异，HOME 已注入子进程使得 autocrlf 生效）
            2. git ls-files --others --exclude-standard → 未跟踪文件
               （自动遵守 .gitignore，无需手写排除规则）
         */
        List<Map<String, String>> changes = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        appendTrackedChanges(changes, seen, projectRoot);
        appendUntrackedFiles(changes, seen, projectRoot);

        result.put("changes", changes);
        log.info("[Git] 仓库状态: {} 个变更文件", changes.size());
        if (!changes.isEmpty()) {
            for (Map<String, String> c : changes) {
                log.info("[Git]   {} [{}]", c.get("file"), c.get("label"));
            }
        }

        // 是否有 Token
        result.put("hasToken", gitAuthStore.hasToken(projectRoot));

        // 远程仓库信息
        GitCommandExecutor.GitResult remoteResult = gitExecutor.execute(projectRoot,
                "remote", "get-url", "origin");
        result.put("remoteUrl", remoteResult.success() ? remoteResult.output().trim() : "");

        return result;
    }

    @Override
    public Map<String, Object> diff(String projectRoot, String file, boolean staged) {
        Map<String, Object> result = new LinkedHashMap<>();

        List<String> args = new ArrayList<>();
        args.add("diff");
        if (staged) {
            args.add("--cached");
        }
        // 始终以 HEAD 为基准做对比（git diff [--cached] HEAD -- file）
        // 这样 diff 展示的是工作区/暂存区 vs 最新提交，而非工作区 vs 暂存区
        args.add("HEAD");
        if (file != null && !file.isEmpty()) {
            args.add("--");
            args.add(file);
        }

        GitCommandExecutor.GitResult diffResult = gitExecutor.execute(
                projectRoot, args.toArray(new String[0]));

        // stderr 已在 GitCommandExecutor 中分离，output 不含 warning
        result.put("success", diffResult.success());
        result.put("diff", diffResult.output());
        return result;
    }

    @Override
    public Map<String, Object> add(String projectRoot, List<String> files, boolean all) {
        GitCommandExecutor.GitResult gitResult;
        if (all) {
            gitResult = gitExecutor.execute(projectRoot, "add", "-A");
        } else if (files != null && !files.isEmpty()) {
            String[] fileArray = files.toArray(new String[0]);
            String[] args = new String[fileArray.length + 1];
            args[0] = "add";
            System.arraycopy(fileArray, 0, args, 1, fileArray.length);
            gitResult = gitExecutor.execute(projectRoot, args);
        } else {
            return GitResults.error("请指定 files 或设置 all=true");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", gitResult.success());
        if (!gitResult.success()) {
            result.put("error", gitResult.output());
        }
        return result;
    }

    @Override
    public Map<String, Object> commit(String projectRoot, String message) {
        if (message == null || message.isEmpty()) {
            return GitResults.error("缺少提交信息");
        }

        // 检查是否有暂存的变更
        GitCommandExecutor.GitResult diffCheck = gitExecutor.execute(projectRoot,
                "diff", "--cached", "--quiet");
        if (diffCheck.success()) {
            return GitResults.error("暂存区没有变更，请先暂存文件");
        }

        GitCommandExecutor.GitResult commitResult = gitExecutor.executeWithStoredAuth(
                projectRoot, "commit", "-m", message);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", commitResult.success());
        result.put("output", commitResult.output());
        if (!commitResult.success()) {
            result.put("error", commitResult.output());
        }
        return result;
    }

    @Override
    public Map<String, Object> log(String projectRoot, int maxCount) {
        Map<String, Object> result = new LinkedHashMap<>();

        GitCommandExecutor.GitResult logResult = gitExecutor.execute(projectRoot,
                "log", "--oneline", "-n", String.valueOf(maxCount));

        result.put("success", logResult.success());
        if (logResult.success()) {
            result.put("log", logResult.output());
        } else {
            result.put("error", logResult.output());
        }
        return result;
    }

    // ==================== 变更清单收集 ====================

    /** 已跟踪文件的真正内容差异：git diff --name-only HEAD */
    private void appendTrackedChanges(List<Map<String, String>> changes,
                                      Set<String> seen,
                                      String projectRoot) {
        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot,
                "diff", "--name-only", "HEAD");

        if (!r.success() || r.output().isBlank()) {
            return;
        }

        for (String file : r.output().split("\n")) {
            file = file.trim();
            if (file.isBlank()) {
                continue;
            }
            if (isExcludedPath(file)) {
                continue;  // 过滤构建产物
            }
            if (!seen.add(file)) {
                continue;
            }
            Map<String, String> c = new LinkedHashMap<>();
            c.put("file", file);
            c.put("status", "modified");
            c.put("label", "已修改");
            changes.add(c);
        }
    }

    /** 未跟踪文件：git ls-files --others --exclude-standard（已遵守 .gitignore） */
    private void appendUntrackedFiles(List<Map<String, String>> changes,
                                      Set<String> seen,
                                      String projectRoot) {
        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot,
                "ls-files", "--others", "--exclude-standard");

        if (!r.success() || r.output().isBlank()) {
            return;
        }

        for (String file : r.output().split("\n")) {
            file = file.trim();
            if (file.isBlank()) {
                continue;
            }
            if (isExcludedPath(file)) {
                continue;  // 过滤构建产物/快照等
            }
            if (!seen.add(file)) {
                continue;
            }
            Map<String, String> c = new LinkedHashMap<>();
            c.put("file", file);
            c.put("status", "untracked");
            c.put("label", "未跟踪");
            changes.add(c);
        }
    }

    /** 硬编码排除常见构建产物 / 自动生成目录 / 临时文件 / 纯目录 */
    private static boolean isExcludedPath(String path) {
        // 纯目录（以 / 或 \ 结尾）— 不显示
        if (path.endsWith("/") || path.endsWith("\\")) {
            return true;
        }
        // 目录前缀匹配
        String[] excludedDirs = {
            "target/", "node_modules/", "dist/", "build/",
            "snapshots/", "data/", "logs/", ".git/",
            "BOOT-INF/", "__pycache__/", ".idea/", ".vscode/",
            "electron/release/", "electron/node_modules/", "electron/jre/",
            "frontend/dist/", "frontend/node_modules/", "frontend/node/",
            "src/main/resources/static/",
            "ylcode/", "snapshots/", "script/",
            "temp_diff", "temp_untracked"
        };
        for (String dir : excludedDirs) {
            if (path.startsWith(dir)) {
                return true;
            }
        }
        // 文件/扩展名匹配
        return path.endsWith(".class") || path.endsWith(".jar")
            || path.endsWith(".pyc") || path.startsWith("~");
    }
}