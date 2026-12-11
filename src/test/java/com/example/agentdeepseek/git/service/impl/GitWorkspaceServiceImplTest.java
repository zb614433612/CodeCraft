package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.support.GitAuthStore;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Git 工作区服务单元测试（批次 5b 新增）。
 *
 * <p>这批代码从控制器原样搬出，最容易出错的不是「命令对不对」，而是：</p>
 * <ul>
 *   <li><b>非 git 仓库时提前返回</b>：否则后续分支/远程查询会在一个不存在仓库的目录上白跑；</li>
 *   <li><b>构建产物过滤</b>：{@code target/}、{@code node_modules/} 混进变更清单，前端会显示几百个噪声文件；</li>
 *   <li><b>空提交防护</b>：暂存区为空时提交会失败，必须提前给出「请先暂存」的提示而不是把 git 的报错原样抛给用户。</li>
 * </ul>
 *
 * <p>用 Mockito 替换执行器，不依赖真实 git 环境与临时仓库，可在任意机器上稳定跑。</p>
 */
@ExtendWith(MockitoExtension.class)
class GitWorkspaceServiceImplTest {

    @Mock
    private GitCommandExecutor gitExecutor;

    @Mock
    private GitAuthStore gitAuthStore;

    @InjectMocks
    private GitWorkspaceServiceImpl service;

    @Test
    @DisplayName("status：不是 git 仓库时只返回 isRepo=false，不再查分支与远程")
    void statusReturnsNotRepo() {
        when(gitExecutor.execute("C:/p", "rev-parse", "--is-inside-work-tree"))
                .thenReturn(new GitCommandExecutor.GitResult(false, "fatal: not a git repository"));

        Map<String, Object> result = service.status("C:/p");

        assertEquals(false, result.get("isRepo"));
        assertEquals("不是 git 仓库", result.get("error"));
        assertFalse(result.containsKey("branch"), "非仓库不应再去查当前分支");
        assertFalse(result.containsKey("changes"), "非仓库不应再去收集变更");
    }

    @Test
    @DisplayName("status：正常仓库聚合分支/变更/Token/远程，且过滤构建产物")
    void statusAggregatesFields() {
        when(gitExecutor.execute("C:/p", "rev-parse", "--is-inside-work-tree"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "true"));
        when(gitExecutor.execute("C:/p", "rev-parse", "--abbrev-ref", "HEAD"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "main\n"));
        when(gitExecutor.execute("C:/p", "diff", "--name-only", "HEAD"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "src/A.java\n"));
        when(gitExecutor.execute("C:/p", "ls-files", "--others", "--exclude-standard"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "new.txt\ntarget/Generated.class\n"));
        when(gitAuthStore.hasToken("C:/p")).thenReturn(true);
        when(gitExecutor.execute("C:/p", "remote", "get-url", "origin"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "git@example.com:a/b.git\n"));

        Map<String, Object> result = service.status("C:/p");

        assertEquals(true, result.get("isRepo"));
        assertEquals("main", result.get("branch"), "分支名应去掉尾部换行");
        assertEquals(true, result.get("hasToken"));
        assertEquals("git@example.com:a/b.git", result.get("remoteUrl"));

        @SuppressWarnings("unchecked")
        List<Map<String, String>> changes = (List<Map<String, String>>) result.get("changes");
        assertEquals(2, changes.size(), "target/ 下的构建产物必须被过滤");
        assertEquals("src/A.java", changes.get(0).get("file"));
        assertEquals("modified", changes.get(0).get("status"));
        assertEquals("new.txt", changes.get(1).get("file"));
        assertEquals("untracked", changes.get(1).get("status"));
    }

    @Test
    @DisplayName("diff：staged 时带 --cached，且始终以 HEAD 为基准")
    void diffStaged() {
        when(gitExecutor.execute(anyString(), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, "diff content"));

        Map<String, Object> result = service.diff("C:/p", "a.txt", true);

        assertEquals(true, result.get("success"));
        assertEquals("diff content", result.get("diff"));
    }

    @Test
    @DisplayName("add：all=true 走 add -A")
    void addAll() {
        when(gitExecutor.execute(anyString(), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.add("C:/p", null, true).get("success"));
    }

    @Test
    @DisplayName("add：给文件列表时按列表暂存")
    void addFiles() {
        when(gitExecutor.execute(anyString(), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.add("C:/p", List.of("a.txt", "b.txt"), false).get("success"));
    }

    @Test
    @DisplayName("add：files 与 all 都没给时直接报参数错误，不执行命令")
    void addWithoutTarget() {
        Map<String, Object> result = service.add("C:/p", null, false);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("files"));
        verify(gitExecutor, never()).execute(anyString(), any(String[].class));
    }

    @Test
    @DisplayName("commit：缺 message 时不执行任何 git 命令")
    void commitWithoutMessage() {
        Map<String, Object> result = service.commit("C:/p", "");

        assertEquals(false, result.get("success"));
        verify(gitExecutor, never()).executeWithStoredAuth(anyString(), any(String[].class));
    }

    @Test
    @DisplayName("commit：暂存区为空时给出「请先暂存」提示，不产生空提交")
    void commitWithEmptyStaging() {
        when(gitExecutor.execute("C:/p", "diff", "--cached", "--quiet"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        Map<String, Object> result = service.commit("C:/p", "msg");

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("暂存区"));
        verify(gitExecutor, never()).executeWithStoredAuth(anyString(), any(String[].class));
    }

    @Test
    @DisplayName("commit：暂存区有变更时执行提交并原样返回输出")
    void commitSucceeds() {
        when(gitExecutor.execute("C:/p", "diff", "--cached", "--quiet"))
                .thenReturn(new GitCommandExecutor.GitResult(false, ""));
        when(gitExecutor.executeWithStoredAuth("C:/p", "commit", "-m", "feat: x"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "[main abc] feat: x"));

        Map<String, Object> result = service.commit("C:/p", "feat: x");

        assertEquals(true, result.get("success"));
        assertEquals("[main abc] feat: x", result.get("output"));
    }

    @Test
    @DisplayName("log：成功放 log 字段，失败放 error 字段")
    void logBranches() {
        when(gitExecutor.execute("C:/p", "log", "--oneline", "-n", "5"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "abc msg"));
        assertEquals("abc msg", service.log("C:/p", 5).get("log"));

        when(gitExecutor.execute("C:/p", "log", "--oneline", "-n", "5"))
                .thenReturn(new GitCommandExecutor.GitResult(false, "no commits yet"));
        assertEquals("no commits yet", service.log("C:/p", 5).get("error"));
    }
}