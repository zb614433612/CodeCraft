package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.support.GitCommandExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

/**
 * Git 远程配置服务单元测试（批次 5b-2）。
 *
 * <p>核心语义：同一个接口既「新增」又「修改」—— 已存在同名 remote 时必须走 set-url，
 * 否则 add 会报 already exists，用户看到的是失败，而实际期望是「改地址」。</p>
 */
@ExtendWith(MockitoExtension.class)
class GitRemoteServiceImplTest {

    @Mock
    private GitCommandExecutor gitExecutor;

    @InjectMocks
    private GitRemoteServiceImpl service;

    @Test
    @DisplayName("save：remote 已存在时走 set-url")
    void saveExistingUsesSetUrl() {
        when(gitExecutor.execute("C:/p", "remote", "get-url", "origin"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "git@old:a/b.git"));
        when(gitExecutor.execute("C:/p", "remote", "set-url", "origin", "git@new:a/b.git"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        Map<String, Object> result = service.save("C:/p", "origin", "git@new:a/b.git");

        assertEquals(true, result.get("success"));
    }

    @Test
    @DisplayName("save：remote 不存在时走 add")
    void saveNewUsesAdd() {
        when(gitExecutor.execute("C:/p", "remote", "get-url", "origin"))
                .thenReturn(new GitCommandExecutor.GitResult(false, "error: No such remote"));
        when(gitExecutor.execute("C:/p", "remote", "add", "origin", "git@new:a/b.git"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        Map<String, Object> result = service.save("C:/p", "origin", "git@new:a/b.git");

        assertEquals(true, result.get("success"));
    }

    @Test
    @DisplayName("save：缺参数时返回错误")
    void saveWithMissingParams() {
        assertEquals(false, service.save("C:/p", null, "url").get("success"));
        assertEquals(false, service.save("C:/p", "origin", "").get("success"));
    }

    @Test
    @DisplayName("remove：原样转发结果")
    void removeForwardsResult() {
        when(gitExecutor.execute("C:/p", "remote", "remove", "origin"))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.remove("C:/p", "origin").get("success"));
    }
}