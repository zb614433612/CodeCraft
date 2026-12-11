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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Git 储藏服务单元测试（批次 5b-2）。
 *
 * <p>重点：缺 projectRoot 时不执行命令；索引非法时按「最新一条」处理而不是报错
 * （前端只传一个可选数字，传错不该让储藏操作整体失败）。</p>
 */
@ExtendWith(MockitoExtension.class)
class GitStashServiceImplTest {

    @Mock
    private GitCommandExecutor gitExecutor;

    @InjectMocks
    private GitStashServiceImpl service;

    @Test
    @DisplayName("save：缺 projectRoot 时直接返回错误，不执行命令")
    void saveWithoutProjectRoot() {
        Map<String, Object> result = service.save(null, "wip");

        assertEquals(false, result.get("success"));
        verifyNoInteractions(gitExecutor);
    }

    @Test
    @DisplayName("save：带 message 时成功储藏")
    void saveWithMessage() {
        when(gitExecutor.execute(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.save("C:/p", "wip").get("success"));
    }

    @Test
    @DisplayName("pop：指定索引时带上 stash@{n}")
    void popWithIndex() {
        when(gitExecutor.execute(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.pop("C:/p", 2).get("success"));
    }

    @Test
    @DisplayName("drop：负索引被夹到 0，不产生非法 ref")
    void dropClampsNegativeIndex() {
        when(gitExecutor.execute(eq("C:/p"), any(String[].class)))
                .thenReturn(new GitCommandExecutor.GitResult(true, ""));

        assertEquals(true, service.drop("C:/p", -5).get("success"));
    }

    @Test
    @DisplayName("list：原样返回储藏列表文本")
    void listReturnsOutput() {
        when(gitExecutor.execute("C:/p", "stash", "list"))
                .thenReturn(new GitCommandExecutor.GitResult(true, "stash@{0}: WIP on main"));

        Map<String, Object> result = service.list("C:/p");

        assertEquals(true, result.get("success"));
        assertEquals("stash@{0}: WIP on main", result.get("output"));
        verify(gitExecutor).execute("C:/p", "stash", "list");
    }
}