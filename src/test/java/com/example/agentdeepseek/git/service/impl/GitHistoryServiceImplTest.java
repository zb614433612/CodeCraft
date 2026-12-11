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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Git 历史与还原服务单元测试（批次 5b-2）。
 *
 * <p>这一组的操作都<b>不可逆或难以撤销</b>，所以测试重心是「防护闸门」而不是「命令对不对」：
 * {@code --hard} 必须有 confirm、mode 必须在白名单内、restore/unstage 必须指明目标。</p>
 */
@ExtendWith(MockitoExtension.class)
class GitHistoryServiceImplTest {

    @Mock
    private GitCommandExecutor gitExecutor;

    @Mock
    private GitAuthStore gitAuthStore;

    @InjectMocks
    private GitHistoryServiceImpl service;

    @Test
    @DisplayName("reset：hard 未显式确认时拒绝执行")
    void resetHardRequiresConfirm() {
        Map<String, Object> result = service.reset("C:/p", "hard", "HEAD~1", false);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("confirm"));
        verifyNoInteractions(gitExecutor);
    }

    @Test
    @DisplayName("reset：mode 不在白名单时拒绝执行")
    void resetRejectsUnknownMode() {
        Map<String, Object> result = service.reset("C:/p", "softt", "HEAD~1", true);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("mode"));
        verifyNoInteractions(gitExecutor);
    }

    @Test
    @DisplayName("reset：缺 target 时拒绝执行")
    void resetRequiresTarget() {
        Map<String, Object> result = service.reset("C:/p", "mixed", " ", true);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("target"));
    }

    @Test
    @DisplayName("reset：hard + confirm 时执行")
    void resetHardWithConfirm() {
        when(gitExecutor.execute("C:/p", "reset", "--hard", "HEAD~1"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "HEAD is now at abc123"));

        assertEquals(true, service.reset("C:/p", "hard", "HEAD~1", true).get("success"));
    }

    @Test
    @DisplayName("unstage：既没 files 也没 all 时提示，不执行命令")
    void unstageRequiresTarget() {
        Map<String, Object> result = service.unstage("C:/p", null, false);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("files"));
        verifyNoInteractions(gitExecutor);
    }

    @Test
    @DisplayName("unstage：all=true 时取消全部暂存")
    void unstageAll() {
        when(gitExecutor.execute("C:/p", "reset", "HEAD", "--", "."))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.unstage("C:/p", null, true).get("success"));
    }

    @Test
    @DisplayName("restoreFile：既没 file 也没 all 时提示（避免误丢全部改动）")
    void restoreRequiresTarget() {
        Map<String, Object> result = service.restoreFile("C:/p", null, false);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("file"));
        verifyNoInteractions(gitExecutor);
    }

    @Test
    @DisplayName("restoreFile：还原单个文件时返回可读提示")
    void restoreSingleFile() {
        when(gitExecutor.execute("C:/p", "checkout", "--", "a.txt"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        Map<String, Object> result = service.restoreFile("C:/p", "a.txt", false);

        assertEquals(true, result.get("success"));
        assertTrue(String.valueOf(result.get("output")).contains("a.txt"));
    }

    @Test
    @DisplayName("initRepo：git init 失败时直接把原因返回")
    void initRepoFails() {
        when(gitExecutor.execute("C:/p", "init"))
                .thenReturn(new GitCommandExecutor.GitResult(false, "Permission denied"));

        Map<String, Object> result = service.initRepo("C:/p", null, null);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("git init 失败"));
    }

    @Test
    @DisplayName("initRepo：成功后可设置 remote 与保存 Token")
    void initRepoSetsRemoteAndToken() {
        when(gitExecutor.execute("C:/p", "init"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "Initialized"));
        when(gitExecutor.execute("C:/p", "remote", "get-url", "origin"))
                .thenReturn(new GitCommandExecutor.GitResult(false, ""));
        when(gitExecutor.execute("C:/p", "remote", "add", "origin", "git@x:y.git"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        Map<String, Object> result = service.initRepo("C:/p", "git@x:y.git", "token");

        assertEquals(true, result.get("success"));
        verify(gitAuthStore).saveToken("C:/p", "token");
    }

    @Test
    @DisplayName("initRepo：Token 保存失败不阻断初始化")
    void initRepoToleratesTokenFailure() {
        when(gitExecutor.execute("C:/p", "init"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "Initialized"));
        org.mockito.Mockito.doThrow(new IllegalStateException("加密失败"))
                .when(gitAuthStore).saveToken("C:/p", "token");

        Map<String, Object> result = service.initRepo("C:/p", null, "token");

        assertEquals(true, result.get("success"), "Token 失败不应让 init 整体失败");
    }

    @Test
    @DisplayName("revert：冲突时把 error 改写成可操作提示")
    void revertConflictRewritesError() {
        when(gitExecutor.execute(anyString(), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(false, "CONFLICT (content): Merge conflict"));

        Map<String, Object> result = service.revert("C:/p", "HEAD", false);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("需手动解决冲突"));
    }

    @Test
    @DisplayName("restoreHunks：缺 hunks 时返回错误")
    void restoreHunksRequiresPatch() {
        Map<String, Object> result = service.restoreHunks("C:/p", "a.txt", "");

        assertEquals(false, result.get("success"));
        verify(gitExecutor, never()).executeWithStdin(anyString(), anyString(), any(String[].class));
    }
}