package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.support.GitCommandExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Git 分支与同步服务单元测试（批次 5b-2）。
 *
 * <p>三条最容易被改坏的语义：</p>
 * <ul>
 *   <li><b>跳过符号引用</b>：{@code origin/HEAD -> origin/main} 不是分支，选出来 checkout 必失败；</li>
 *   <li><b>拒绝以 '-' 开头的名字</b>：否则接口变成「传任意 git 选项」的通道；</li>
 *   <li><b>错误改写</b>：merge 冲突、push 被拒绝时要把 git 原文改写成可操作提示。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class GitBranchServiceImplTest {

    @Mock
    private GitCommandExecutor gitExecutor;

    @InjectMocks
    private GitBranchServiceImpl service;

    @Test
    @DisplayName("branches：解析本地分支、当前分支，并跳过远程符号引用")
    void branchesParsesAndSkipsSymbolicRef() {
        when(gitExecutor.execute("C:/p", "branch", "--no-color"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "* main\n  feat/x\n"));
        when(gitExecutor.execute("C:/p", "rev-parse", "--abbrev-ref", "HEAD"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "main\n"));
        when(gitExecutor.execute("C:/p", "branch", "-r", "--no-color"))
                .thenReturn(new GitCommandExecutor.GitResult(true,
                        "  origin/HEAD -> origin/main\n  origin/feat/x\n  origin/only-remote\n"));

        Map<String, Object> result = service.branches("C:/p");

        assertEquals(true, result.get("success"));
        assertEquals("main", result.get("current"));

        @SuppressWarnings("unchecked")
        List<String> branches = (List<String>) result.get("branches");
        assertEquals(List.of("main", "feat/x"), branches);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> remotes = (List<Map<String, Object>>) result.get("remotes");
        assertEquals(2, remotes.size(), "符号引用 origin/HEAD -> 必须被跳过");
        assertEquals("feat/x", remotes.get(0).get("branch"));
        assertEquals(true, remotes.get(0).get("hasLocal"), "本地已有同名分支");
        assertEquals(false, remotes.get(1).get("hasLocal"), "本地没有 only-remote");
    }

    @Test
    @DisplayName("branches：git branch 失败时返回错误，不继续查当前分支")
    void branchesFailsWhenGitFails() {
        when(gitExecutor.execute("C:/p", "branch", "--no-color"))
                .thenReturn(new GitCommandExecutor.GitResult(false, "fatal: not a git repository"));

        Map<String, Object> result = service.branches("C:/p");

        assertEquals(false, result.get("success"));
        assertEquals("fatal: not a git repository", result.get("error"));
        assertFalse(result.containsKey("current"));
    }

    @Test
    @DisplayName("checkoutRemote：名字以 '-' 开头时拒绝执行（防止选项注入）")
    void checkoutRemoteRejectsDashPrefix() {
        Map<String, Object> result = service.checkoutRemote("C:/p", "--force", "main");

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("'-'"));
        verifyNoInteractions(gitExecutor);
    }

    @Test
    @DisplayName("checkoutRemote：本地已有同名分支时直接 switch，不重复建")
    void checkoutRemoteSwitchesWhenLocalExists() {
        when(gitExecutor.execute("C:/p", "rev-parse", "--verify", "--quiet", "refs/heads/feat/x"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));
        when(gitExecutor.execute("C:/p", "switch", "feat/x"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "Switched"));

        Map<String, Object> result = service.checkoutRemote("C:/p", "origin", "feat/x");

        assertEquals(true, result.get("success"));
    }

    @Test
    @DisplayName("merge：冲突时把 error 改写成可操作提示")
    void mergeConflictRewritesError() {
        when(gitExecutor.execute(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(false, "CONFLICT (content): Merge conflict in a.txt"));

        Map<String, Object> result = service.merge("C:/p", "feat/x", false, null);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("需手动解决冲突"));
    }

    @Test
    @DisplayName("push：被拒绝时把 error 改写成「先 pull」提示")
    void pushRejectedRewritesError() {
        when(gitExecutor.executeWithStoredAuth(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(false, "! [rejected] main -> main (non-fast-forward)"));

        Map<String, Object> result = service.push("C:/p", "origin", "main", false, false);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("请先拉取"));
    }

    @Test
    @DisplayName("pull：未指定 remote 时默认 origin")
    void pullDefaultsToOrigin() {
        when(gitExecutor.executeWithStoredAuth(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, "Already up to date."));

        assertEquals(true, service.pull("C:/p", null, null).get("success"));
    }
}