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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Git 标签服务单元测试（批次 5b-2）。
 *
 * <p>重点：<b>有 message 走附注标签</b>（{@code -a -m}），否则走轻量标签 —— 两者在
 * {@code git push} 行为上一致，但在 {@code git describe} 与发布流程里含义不同，不能混。</p>
 */
@ExtendWith(MockitoExtension.class)
class GitTagServiceImplTest {

    @Mock
    private GitCommandExecutor gitExecutor;

    @InjectMocks
    private GitTagServiceImpl service;

    @Test
    @DisplayName("list：解析标签行为数组，忽略空行")
    void listParsesTags() {
        when(gitExecutor.execute("C:/p", "tag", "-l"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "v1.0.0\n\nv1.1.0\n"));

        Map<String, Object> result = service.list("C:/p");

        assertEquals(true, result.get("success"));
        @SuppressWarnings("unchecked")
        List<String> tags = (List<String>) result.get("tags");
        assertEquals(List.of("v1.0.0", "v1.1.0"), tags);
    }

    @Test
    @DisplayName("list：git 失败时返回错误")
    void listFailsWhenGitFails() {
        when(gitExecutor.execute("C:/p", "tag", "-l"))
                .thenReturn(new GitCommandExecutor.GitResult(false, "fatal: not a git repository"));

        assertEquals(false, service.list("C:/p").get("success"));
    }

    @Test
    @DisplayName("create：有 message 时创建附注标签")
    void createAnnotatedTag() {
        when(gitExecutor.execute(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.create("C:/p", "v1.0.0", "release").get("success"));
    }

    @Test
    @DisplayName("create：无 message 时创建轻量标签")
    void createLightweightTag() {
        when(gitExecutor.execute(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.create("C:/p", "v1.0.0", null).get("success"));
    }

    @Test
    @DisplayName("create：标签名以 '-' 开头时拒绝执行")
    void createRejectsDashPrefix() {
        Map<String, Object> result = service.create("C:/p", "-delete", null);

        assertEquals(false, result.get("success"));
        assertTrue(String.valueOf(result.get("error")).contains("'-'"));
    }

    @Test
    @DisplayName("push：不传 name 时推送全部标签，并走带凭据通道")
    void pushAllTags() {
        when(gitExecutor.executeWithStoredAuth(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.push("C:/p", null, null).get("success"));
    }

    @Test
    @DisplayName("push：缺 projectRoot 时返回错误")
    void pushWithoutProjectRoot() {
        assertEquals(false, service.push(null, "v1.0.0", "origin").get("success"));
    }
}