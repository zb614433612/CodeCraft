package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitHistoryService;
import com.example.agentdeepseek.git.support.GitAuthStore;
import com.example.agentdeepseek.git.support.GitCommandExecutor;
import com.example.agentdeepseek.git.support.GitResults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Git 历史与文件还原服务实现（批次 5b-2：从控制器原样搬出，行为不变）。
 *
 * <p>原有防护全部保留：{@code --hard} 的 confirm 闸门、mode 白名单、
 * {@code restore} 的「file 或 all 至少一个」校验、{@code unstage} 的空目标提示。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitHistoryServiceImpl implements GitHistoryService {

    private final GitCommandExecutor gitExecutor;
    private final GitAuthStore gitAuthStore;

    @Override
    public Map<String, Object> reset(String projectRoot, String mode, String target, boolean confirm) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String useMode = (mode == null || mode.isBlank()) ? "mixed" : mode;

        if (target == null || target.isBlank()) {
            return GitResults.error("缺少必要参数 target（如 'HEAD~1'）");
        }
        if (!List.of("soft", "mixed", "hard").contains(useMode)) {
            return GitResults.error("mode 仅支持 soft / mixed / hard，当前值：" + useMode);
        }
        if ("hard".equals(useMode) && !confirm) {
            return GitResults.error("reset --hard 会永久丢弃未提交改动，必须显式传 confirm=true 才执行");
        }

        return GitResults.of(gitExecutor.execute(projectRoot, "reset", "--" + useMode, target));
    }

    @Override
    public Map<String, Object> revert(String projectRoot, String commit, boolean noCommit) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String useCommit = (commit == null || commit.isBlank()) ? "HEAD" : commit;

        List<String> args = new ArrayList<>();
        args.add("revert");
        args.add("--no-edit");
        if (noCommit) {
            args.add("--no-commit");
        }
        args.add(useCommit);

        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot, args.toArray(new String[0]));
        Map<String, Object> result = GitResults.of(r);
        if (!r.success()) {
            String output = r.output();
            if (output.contains("CONFLICT") || output.contains("冲突")) {
                result.put("error", "撤销提交产生冲突，需手动解决冲突文件后暂存并提交。\n" + output);
            }
        }
        return result;
    }

    @Override
    public Map<String, Object> unstage(String projectRoot, List<String> files, boolean all) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }

        GitCommandExecutor.GitResult r;
        if (all) {
            r = gitExecutor.execute(projectRoot, "reset", "HEAD", "--", ".");
        } else if (files != null && !files.isEmpty()) {
            List<String> args = new ArrayList<>();
            args.add("reset");
            args.add("HEAD");
            args.add("--");
            args.addAll(files);
            r = gitExecutor.execute(projectRoot, args.toArray(new String[0]));
        } else {
            return GitResults.error("请指定 files 或设置 all=true");
        }
        return GitResults.of(r);
    }

    @Override
    public Map<String, Object> initRepo(String projectRoot, String remoteUrl, String token) {
        Map<String, Object> result = new LinkedHashMap<>();

        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }

        // 1. git init
        GitCommandExecutor.GitResult initResult = gitExecutor.execute(projectRoot, "init");
        if (!initResult.success()) {
            return GitResults.error("git init 失败: " + initResult.output());
        }
        log.info("Git 仓库初始化成功: {}", projectRoot);

        // 2. 设置 remote（可选）
        if (remoteUrl != null && !remoteUrl.isEmpty()) {
            // 先检查是否已存在 remote origin
            GitCommandExecutor.GitResult checkRemote = gitExecutor.execute(projectRoot, "remote", "get-url", "origin");
            if (checkRemote.success()) {
                gitExecutor.execute(projectRoot, "remote", "set-url", "origin", remoteUrl);
            } else {
                gitExecutor.execute(projectRoot, "remote", "add", "origin", remoteUrl);
            }
            log.info("Git remote 已设置: {}", remoteUrl);
        }

        // 3. 保存 token（可选）
        if (token != null && !token.isEmpty()) {
            try {
                gitAuthStore.saveToken(projectRoot, token);
                log.info("Git Token 已保存");
            } catch (Exception e) {
                // 与搬迁前一致：Token 保存失败不阻断初始化（仓库已建好，凭据可后补）
                log.warn("Git Token 保存失败: {}", e.getMessage());
            }
        }

        result.put("success", true);
        return result;
    }

    @Override
    public Map<String, Object> restoreFile(String projectRoot, String file, boolean all) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        if (!all && (file == null || file.isEmpty())) {
            return GitResults.error("缺少必要参数 file（或设置 all=true 还原全部）");
        }

        GitCommandExecutor.GitResult restoreResult = all
                ? gitExecutor.execute(projectRoot, "checkout", "--", ".")
                : gitExecutor.execute(projectRoot, "checkout", "--", file);

        if (!restoreResult.success()) {
            return GitResults.error(restoreResult.output());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("output", all ? "已还原全部未暂存改动" : "已还原: " + file);
        return result;
    }

    @Override
    public Map<String, Object> showFile(String projectRoot, String file) {
        Map<String, Object> result = new LinkedHashMap<>();

        GitCommandExecutor.GitResult showResult = gitExecutor.execute(projectRoot, "show", "HEAD:" + file);

        result.put("success", showResult.success());
        if (showResult.success()) {
            result.put("content", showResult.output());
        } else {
            result.put("error", showResult.output());
        }
        return result;
    }

    @Override
    public Map<String, Object> restoreHunks(String projectRoot, String file, String hunks) {
        Map<String, Object> result = new LinkedHashMap<>();

        if (projectRoot == null || file == null || hunks == null || hunks.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot、file 或 hunks");
        }

        // 格式化 hunk patch（确保以 --- / +++ 文件头开始）
        String fullPatch = "--- a/" + file + "\n+++ b/" + file + "\n" + hunks;

        GitCommandExecutor.GitResult applyResult = gitExecutor.executeWithStdin(
                projectRoot, fullPatch, "apply", "--reverse", "--unidiff-zero");

        if (!applyResult.success()) {
            return GitResults.error(applyResult.output());
        }
        result.put("success", true);
        result.put("output", "已按块还原: " + file);
        return result;
    }
}