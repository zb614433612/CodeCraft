package com.example.agentdeepseek.git.controller;

import com.example.agentdeepseek.git.service.GitAuthService;
import com.example.agentdeepseek.git.service.GitBranchService;
import com.example.agentdeepseek.git.service.GitHistoryService;
import com.example.agentdeepseek.git.service.GitRemoteService;
import com.example.agentdeepseek.git.service.GitStashService;
import com.example.agentdeepseek.git.service.GitTagService;
import com.example.agentdeepseek.git.service.GitWorkspaceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Git 操作控制器（批次 5b 完成后：只做协议转换）。
 *
 * <p>结构约定：</p>
 * <ul>
 *   <li>控制器<b>不执行任何 git 命令</b>，也不解析 git 输出 —— 全部委托给 7 个领域服务；</li>
 *   <li>唯一保留的逻辑是「请求体字段读取」（{@code getStr} / {@code getBool}），
 *       因为 JSON 里数字/布尔可能是字符串，这个兼容处理属于协议层；</li>
 *   <li>响应仍是 Map（历史契约），改 ApiResponse 会牵动前端全部 Git 面板，单独评估。</li>
 * </ul>
 *
 * <p>服务划分：工作区（状态/差异/暂存/提交/历史）· 凭据 · 储藏 · 分支与同步 · 标签 · 远程配置 · 历史与还原。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/git")
@Tag(name = "Git操作", description = "Git 仓库管理和提交操作")
public class GitController {

    private final GitWorkspaceService gitWorkspaceService;
    private final GitAuthService gitAuthService;
    private final GitStashService gitStashService;
    private final GitBranchService gitBranchService;
    private final GitTagService gitTagService;
    private final GitRemoteService gitRemoteService;
    private final GitHistoryService gitHistoryService;

    public GitController(GitWorkspaceService gitWorkspaceService,
                         GitAuthService gitAuthService,
                         GitStashService gitStashService,
                         GitBranchService gitBranchService,
                         GitTagService gitTagService,
                         GitRemoteService gitRemoteService,
                         GitHistoryService gitHistoryService) {
        this.gitWorkspaceService = gitWorkspaceService;
        this.gitAuthService = gitAuthService;
        this.gitStashService = gitStashService;
        this.gitBranchService = gitBranchService;
        this.gitTagService = gitTagService;
        this.gitRemoteService = gitRemoteService;
        this.gitHistoryService = gitHistoryService;
    }

    // ==================== 工作区（状态 / 差异 / 暂存 / 提交 / 历史） ====================

    @Operation(summary = "获取仓库状态")
    @GetMapping("/status")
    public Map<String, Object> getStatus(@RequestParam String projectRoot) {
        return gitWorkspaceService.status(projectRoot);
    }

    @Operation(summary = "获取文件 Diff")
    @GetMapping("/diff")
    public Map<String, Object> getDiff(
            @RequestParam String projectRoot,
            @RequestParam(defaultValue = "") String file,
            @RequestParam(defaultValue = "false") boolean staged) {
        return gitWorkspaceService.diff(projectRoot, file, staged);
    }

    @Operation(summary = "暂存文件")
    @PostMapping("/add")
    public Map<String, Object> addFiles(@RequestBody Map<String, Object> body) {
        String projectRoot = getStr(body, "projectRoot");
        @SuppressWarnings("unchecked")
        List<String> files = (List<String>) body.get("files");
        boolean all = getBool(body, "all");
        return gitWorkspaceService.add(projectRoot, files, all);
    }

    @Operation(summary = "执行提交")
    @PostMapping("/commit")
    public Map<String, Object> commit(@RequestBody Map<String, Object> body) {
        return gitWorkspaceService.commit(getStr(body, "projectRoot"), getStr(body, "message"));
    }

    @Operation(summary = "获取提交历史")
    @GetMapping("/log")
    public Map<String, Object> getLog(
            @RequestParam String projectRoot,
            @RequestParam(defaultValue = "20") int maxCount) {
        return gitWorkspaceService.log(projectRoot, maxCount);
    }

    // ==================== 凭据 ====================

    @Operation(summary = "保存 Git Token")
    @PostMapping("/auth")
    public Map<String, Object> saveAuth(@RequestBody Map<String, String> body) {
        return gitAuthService.saveToken(body.get("projectRoot"), body.get("token"));
    }

    @Operation(summary = "检查 Git Token")
    @GetMapping("/auth")
    public Map<String, Object> checkAuth(@RequestParam String projectRoot) {
        return gitAuthService.hasToken(projectRoot);
    }

    @Operation(summary = "清除 Git Token")
    @DeleteMapping("/auth")
    public Map<String, Object> clearAuth(@RequestParam String projectRoot) {
        return gitAuthService.clearToken(projectRoot);
    }

    // ==================== 初始化 ====================

    @Operation(summary = "初始化 Git 仓库")
    @PostMapping("/init")
    public Map<String, Object> initRepo(@RequestBody Map<String, Object> body) {
        return gitHistoryService.initRepo(getStr(body, "projectRoot"),
                getStr(body, "remoteUrl"), getStr(body, "token"));
    }

    // ==================== 远程同步（pull / fetch / push） ====================

    @Operation(summary = "拉取远程更新", description = "git pull [remote] [branch]，自动注入已保存 Token")
    @PostMapping("/pull")
    public Map<String, Object> pull(@RequestBody Map<String, Object> body) {
        return gitBranchService.pull(getStr(body, "projectRoot"),
                getStr(body, "remote"), getStr(body, "branch"));
    }

    @Operation(summary = "获取远程更新", description = "git fetch [--prune] [remote]，不合并")
    @PostMapping("/fetch")
    public Map<String, Object> fetch(@RequestBody Map<String, Object> body) {
        return gitBranchService.fetch(getStr(body, "projectRoot"),
                getStr(body, "remote"), getBool(body, "prune"));
    }

    @Operation(summary = "推送到远程", description = "git push [-u] [--force] <remote> [branch]，自动注入已保存 Token")
    @PostMapping("/push")
    public Map<String, Object> push(@RequestBody Map<String, Object> body) {
        return gitBranchService.push(getStr(body, "projectRoot"), getStr(body, "remote"),
                getStr(body, "branch"), getBool(body, "setUpstream"), getBool(body, "force"));
    }

    // ==================== 撤销暂存 ====================

    @Operation(summary = "取消暂存", description = "git reset HEAD -- <files>；all=true 取消全部暂存（保留工作区改动）")
    @PostMapping("/unstage")
    public Map<String, Object> unstage(@RequestBody Map<String, Object> body) {
        String projectRoot = getStr(body, "projectRoot");
        @SuppressWarnings("unchecked")
        List<String> files = (List<String>) body.get("files");
        return gitHistoryService.unstage(projectRoot, files, getBool(body, "all"));
    }

    // ==================== 储藏（stash） ====================

    @Operation(summary = "储藏当前改动", description = "git stash push [-m message]")
    @PostMapping("/stash")
    public Map<String, Object> stashSave(@RequestBody Map<String, Object> body) {
        return gitStashService.save(getStr(body, "projectRoot"), getStr(body, "message"));
    }

    @Operation(summary = "列出储藏记录", description = "git stash list（返回原始列表文本）")
    @GetMapping("/stash")
    public Map<String, Object> stashList(@RequestParam String projectRoot) {
        return gitStashService.list(projectRoot);
    }

    @Operation(summary = "弹出储藏", description = "git stash pop [stash@{n}]")
    @PostMapping("/stash/pop")
    public Map<String, Object> stashPop(@RequestBody Map<String, Object> body) {
        return gitStashService.pop(getStr(body, "projectRoot"), getIndex(body));
    }

    @Operation(summary = "删除储藏", description = "git stash drop [stash@{n}]")
    @PostMapping("/stash/drop")
    public Map<String, Object> stashDrop(@RequestBody Map<String, Object> body) {
        return gitStashService.drop(getStr(body, "projectRoot"), getIndex(body));
    }

    // ==================== 分支（branches / switch / create / delete / merge） ====================

    @Operation(summary = "获取分支列表", description = "返回本地分支、远程分支（含是否已有同名本地分支）与当前分支名")
    @GetMapping("/branches")
    public Map<String, Object> getBranches(@RequestParam String projectRoot) {
        return gitBranchService.branches(projectRoot);
    }

    @Operation(summary = "检出远程分支到本地", description = "本地已有同名分支时直接切换；否则建立跟踪分支并切换")
    @PostMapping("/branch/checkout-remote")
    public Map<String, Object> branchCheckoutRemote(@RequestBody Map<String, Object> body) {
        return gitBranchService.checkoutRemote(getStr(body, "projectRoot"),
                getStr(body, "remote"), getStr(body, "branch"));
    }

    @Operation(summary = "切换分支", description = "git switch <name>")
    @PostMapping("/branch/switch")
    public Map<String, Object> branchSwitch(@RequestBody Map<String, Object> body) {
        return gitBranchService.switchBranch(getStr(body, "projectRoot"), getStr(body, "name"));
    }

    @Operation(summary = "创建分支", description = "git switch -c <name>（switch=true）或 git branch <name>")
    @PostMapping("/branch/create")
    public Map<String, Object> branchCreate(@RequestBody Map<String, Object> body) {
        return gitBranchService.createBranch(getStr(body, "projectRoot"),
                getStr(body, "name"), getBool(body, "switch"));
    }

    @Operation(summary = "删除分支", description = "git branch -d/-D <name>")
    @PostMapping("/branch/delete")
    public Map<String, Object> branchDelete(@RequestBody Map<String, Object> body) {
        return gitBranchService.deleteBranch(getStr(body, "projectRoot"),
                getStr(body, "name"), getBool(body, "force"));
    }

    @Operation(summary = "合并分支", description = "git merge [--no-ff] [-m message] <branch>，合并到当前分支")
    @PostMapping("/merge")
    public Map<String, Object> merge(@RequestBody Map<String, Object> body) {
        return gitBranchService.merge(getStr(body, "projectRoot"), getStr(body, "branch"),
                getBool(body, "noFf"), getStr(body, "message"));
    }

    // ==================== 历史操作（reset / revert） ====================

    @Operation(summary = "回退提交", description = "git reset --soft/--mixed/--hard <target>；hard 必须 confirm=true")
    @PostMapping("/reset")
    public Map<String, Object> reset(@RequestBody Map<String, Object> body) {
        return gitHistoryService.reset(getStr(body, "projectRoot"), getStr(body, "mode"),
                getStr(body, "target"), getBool(body, "confirm"));
    }

    @Operation(summary = "撤销指定提交", description = "git revert --no-edit [--no-commit] <commit>")
    @PostMapping("/revert")
    public Map<String, Object> revert(@RequestBody Map<String, Object> body) {
        return gitHistoryService.revert(getStr(body, "projectRoot"),
                getStr(body, "commit"), getBool(body, "noCommit"));
    }

    // ==================== 文件还原 ====================

    @Operation(summary = "还原/撤销文件改动", description = "还原未暂存的修改（git checkout -- <file>）；all=true 时还原全部")
    @PostMapping("/restore")
    public Map<String, Object> restoreFile(@RequestBody Map<String, Object> body) {
        return gitHistoryService.restoreFile(getStr(body, "projectRoot"),
                getStr(body, "file"), getBool(body, "all"));
    }

    @Operation(summary = "获取HEAD版本文件", description = "获取指定文件在HEAD提交中的原始内容 (git show HEAD:file)")
    @GetMapping("/show")
    public Map<String, Object> showFile(
            @RequestParam String projectRoot,
            @RequestParam String file) {
        return gitHistoryService.showFile(projectRoot, file);
    }

    @Operation(summary = "按块还原文件改动", description = "还原指定文件中选中的 diff hunks (git apply --reverse)")
    @PostMapping("/restore-hunks")
    public Map<String, Object> restoreHunks(@RequestBody Map<String, String> body) {
        return gitHistoryService.restoreHunks(body.get("projectRoot"),
                body.get("file"), body.get("hunks"));
    }

    // ==================== 标签（tag） ====================

    @Operation(summary = "获取标签列表", description = "git tag -l，返回标签数组")
    @GetMapping("/tags")
    public Map<String, Object> getTags(@RequestParam String projectRoot) {
        return gitTagService.list(projectRoot);
    }

    @Operation(summary = "创建标签", description = "git tag [-a -m message] <name>")
    @PostMapping("/tag")
    public Map<String, Object> tagCreate(@RequestBody Map<String, Object> body) {
        return gitTagService.create(getStr(body, "projectRoot"),
                getStr(body, "name"), getStr(body, "message"));
    }

    @Operation(summary = "删除本地标签", description = "git tag -d <name>")
    @DeleteMapping("/tag")
    public Map<String, Object> tagDelete(@RequestParam String projectRoot, @RequestParam String name) {
        return gitTagService.delete(projectRoot, name);
    }

    @Operation(summary = "推送标签", description = "git push <remote> <name>；不传 name 则推送全部标签 --tags")
    @PostMapping("/tag/push")
    public Map<String, Object> tagPush(@RequestBody Map<String, Object> body) {
        return gitTagService.push(getStr(body, "projectRoot"),
                getStr(body, "name"), getStr(body, "remote"));
    }

    // ==================== 远程仓库管理（remote） ====================

    @Operation(summary = "获取远程仓库列表", description = "git remote -v（返回原始文本）")
    @GetMapping("/remotes")
    public Map<String, Object> getRemotes(@RequestParam String projectRoot) {
        return gitRemoteService.list(projectRoot);
    }

    @Operation(summary = "添加/修改远程仓库", description = "不存在则 git remote add，已存在则 git remote set-url")
    @PostMapping("/remote")
    public Map<String, Object> remoteSave(@RequestBody Map<String, Object> body) {
        return gitRemoteService.save(getStr(body, "projectRoot"),
                getStr(body, "name"), getStr(body, "url"));
    }

    @Operation(summary = "删除远程仓库", description = "git remote remove <name>（仅移除本地配置）")
    @DeleteMapping("/remote")
    public Map<String, Object> remoteRemove(@RequestParam String projectRoot, @RequestParam String name) {
        return gitRemoteService.remove(projectRoot, name);
    }

    // ==================== 请求体解析 ====================

    /** 从请求体安全读取字符串参数 */
    private static String getStr(Map<String, Object> body, String key) {
        Object v = body.get(key);
        return v != null ? String.valueOf(v) : null;
    }

    /** 从请求体安全读取布尔参数（兼容 Boolean 与 "true" 字符串） */
    private static boolean getBool(Map<String, Object> body, String key) {
        Object v = body.get(key);
        return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v));
    }

    /** 储藏索引：非数字或缺失时返回 null（服务侧按「最新一条」处理） */
    private static Integer getIndex(Map<String, Object> body) {
        Object v = body.get("index");
        if (v == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}