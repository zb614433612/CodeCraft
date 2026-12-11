package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitBranchService;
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
 * Git 分支与远程同步服务实现（批次 5b-2：从控制器原样搬出，行为不变）。
 *
 * <p>搬迁时特意保留了控制器里两个「看起来可以合并、实际不能合并」的判断：</p>
 * <ul>
 *   <li>远程分支列表里跳过含 {@code ->} 的符号引用（{@code origin/HEAD -> origin/main}），
 *       它不是真分支，选出来 checkout 必失败；</li>
 *   <li>远程名 / 分支名拒绝以 {@code -} 开头，否则接口会变成「传任意 git 选项」的通道。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitBranchServiceImpl implements GitBranchService {

    private final GitCommandExecutor gitExecutor;

    @Override
    public Map<String, Object> branches(String projectRoot) {
        Map<String, Object> result = new LinkedHashMap<>();
        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot, "branch", "--no-color");
        if (!r.success()) {
            result.put("success", false);
            result.put("error", r.output());
            return result;
        }
        List<String> branches = new ArrayList<>();
        for (String line : r.output().split("\n")) {
            String name = line.replace("*", "").trim();
            if (!name.isEmpty()) {
                branches.add(name);
            }
        }
        GitCommandExecutor.GitResult cur = gitExecutor.execute(projectRoot, "rev-parse", "--abbrev-ref", "HEAD");
        result.put("success", true);
        result.put("current", cur.success() ? cur.output().trim() : "");
        // branches 保留旧字段（本地分支名数组）：老前端/工具还按它渲染
        result.put("branches", branches);
        result.put("remotes", listRemoteBranches(projectRoot, branches));
        return result;
    }

    /**
     * 读取远程分支（git branch -r）。
     *
     * <p>远程名和分支名都可能带斜杠，只能按「第一个 / 之前是远程名」切分 ——
     * 规则写在服务端一处，三个视图（抽屉、工作区标签、代码视角）就不用各拆一遍。</p>
     */
    private List<Map<String, Object>> listRemoteBranches(String projectRoot, List<String> locals) {
        List<Map<String, Object>> remotes = new ArrayList<>();
        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot, "branch", "-r", "--no-color");
        if (!r.success()) {
            // 没有远程仓库 / 还没 fetch 过都会走到这里：返回空列表，不让整个分支面板失败
            return remotes;
        }
        Set<String> localSet = new HashSet<>(locals);
        for (String line : r.output().split("\n")) {
            String raw = line.trim();
            if (raw.isEmpty() || raw.contains("->")) {
                continue;
            }
            int slash = raw.indexOf('/');
            if (slash <= 0 || slash == raw.length() - 1) {
                continue;
            }
            String branch = raw.substring(slash + 1);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", raw);
            item.put("remote", raw.substring(0, slash));
            item.put("branch", branch);
            item.put("hasLocal", localSet.contains(branch));
            remotes.add(item);
        }
        return remotes;
    }

    @Override
    public Map<String, Object> checkoutRemote(String projectRoot, String remote, String branch) {
        if (projectRoot == null || projectRoot.isEmpty()
                || remote == null || remote.isEmpty()
                || branch == null || branch.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot / remote / branch");
        }
        // 这两个值会作为 git 参数传下去：以 '-' 开头会被当成选项（如 --force / --orphan），
        // 不加这条拦截，接口就成了「传任意 git 选项」的通道。
        if (remote.startsWith("-") || branch.startsWith("-")) {
            return GitResults.error("参数不合法：远程名与分支名不能以 '-' 开头");
        }

        // 本地已有同名分支：语义是「切过去」，不重复建（否则会报 already exists）
        GitCommandExecutor.GitResult exists = gitExecutor.execute(projectRoot,
                "rev-parse", "--verify", "--quiet", "refs/heads/" + branch);
        if (exists.success()) {
            return GitResults.of(gitExecutor.execute(projectRoot, "switch", branch));
        }
        return GitResults.of(gitExecutor.execute(projectRoot,
                "switch", "-c", branch, "--track", remote + "/" + branch));
    }

    @Override
    public Map<String, Object> switchBranch(String projectRoot, String name) {
        if (projectRoot == null || projectRoot.isEmpty() || name == null || name.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot 或 name");
        }
        if (name.startsWith("-")) {
            return GitResults.error("参数不合法：分支名不能以 '-' 开头");
        }
        return GitResults.of(gitExecutor.execute(projectRoot, "switch", name));
    }

    @Override
    public Map<String, Object> createBranch(String projectRoot, String name, boolean switchTo) {
        if (projectRoot == null || projectRoot.isEmpty() || name == null || name.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot 或 name");
        }
        if (name.startsWith("-")) {
            return GitResults.error("参数不合法：分支名不能以 '-' 开头");
        }
        GitCommandExecutor.GitResult r = switchTo
                ? gitExecutor.execute(projectRoot, "switch", "-c", name)
                : gitExecutor.execute(projectRoot, "branch", name);
        return GitResults.of(r);
    }

    @Override
    public Map<String, Object> deleteBranch(String projectRoot, String name, boolean force) {
        if (projectRoot == null || projectRoot.isEmpty() || name == null || name.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot 或 name");
        }
        if (name.startsWith("-")) {
            return GitResults.error("参数不合法：分支名不能以 '-' 开头");
        }
        GitCommandExecutor.GitResult r = force
                ? gitExecutor.execute(projectRoot, "branch", "-D", name)
                : gitExecutor.execute(projectRoot, "branch", "-d", name);
        return GitResults.of(r);
    }

    @Override
    public Map<String, Object> merge(String projectRoot, String branch, boolean noFf, String message) {
        if (projectRoot == null || projectRoot.isEmpty() || branch == null || branch.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot 或 branch");
        }
        if (branch.startsWith("-")) {
            return GitResults.error("参数不合法：分支名不能以 '-' 开头");
        }

        List<String> args = new ArrayList<>();
        args.add("merge");
        if (noFf) {
            args.add("--no-ff");
        }
        if (message != null && !message.isBlank()) {
            args.add("-m");
            args.add(message);
        }
        args.add(branch);

        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot, args.toArray(new String[0]));
        Map<String, Object> result = GitResults.of(r);
        if (!r.success()) {
            String output = r.output();
            if (output.contains("CONFLICT") || output.contains("冲突")) {
                result.put("error", "合并产生冲突，需手动解决冲突文件后暂存并提交。\n" + output);
            }
        }
        return result;
    }

    @Override
    public Map<String, Object> pull(String projectRoot, String remote, String branch) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String useRemote = (remote == null || remote.isBlank()) ? "origin" : remote;

        List<String> args = new ArrayList<>();
        args.add("pull");
        args.add(useRemote);
        if (branch != null && !branch.isBlank()) {
            args.add(branch);
        }
        return GitResults.of(gitExecutor.executeWithStoredAuth(projectRoot, args.toArray(new String[0])));
    }

    @Override
    public Map<String, Object> fetch(String projectRoot, String remote, boolean prune) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String useRemote = (remote == null || remote.isBlank()) ? "origin" : remote;

        List<String> args = new ArrayList<>();
        args.add("fetch");
        if (prune) {
            args.add("--prune");
        }
        args.add(useRemote);
        return GitResults.of(gitExecutor.executeWithStoredAuth(projectRoot, args.toArray(new String[0])));
    }

    @Override
    public Map<String, Object> push(String projectRoot, String remote, String branch,
                                    boolean setUpstream, boolean force) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String useRemote = (remote == null || remote.isBlank()) ? "origin" : remote;

        List<String> args = new ArrayList<>();
        args.add("push");
        if (setUpstream) {
            args.add("-u");
        }
        if (force) {
            args.add("--force");
        }
        args.add(useRemote);
        if (branch != null && !branch.isBlank()) {
            args.add(branch);
        }

        GitCommandExecutor.GitResult r = gitExecutor.executeWithStoredAuth(projectRoot, args.toArray(new String[0]));
        Map<String, Object> result = GitResults.of(r);
        if (!r.success()) {
            String output = r.output();
            if (output.contains("rejected") || output.contains("non-fast-forward")) {
                result.put("error", "推送被拒绝：远程仓库有更新的提交，请先拉取（pull）再推送。\n" + output);
            }
        }
        return result;
    }
}