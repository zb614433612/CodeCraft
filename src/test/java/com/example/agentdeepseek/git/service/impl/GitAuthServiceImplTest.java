package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.support.GitAuthStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Git 凭据服务单元测试（批次 5b-2）。
 *
 * <p>凭据是安全边界，重点测两件事：<b>参数缺失不落盘</b>、<b>保存失败必须回错误而不是抛异常</b>
 * （抛出去会被全局处理器转成 500，前端只看到「服务器错误」，不知道是加密失败还是权限问题）。</p>
 */
@ExtendWith(MockitoExtension.class)
class GitAuthServiceImplTest {

    @Mock
    private GitAuthStore gitAuthStore;

    @InjectMocks
    private GitAuthServiceImpl service;

    @Test
    @DisplayName("saveToken：缺参数时直接返回错误，不触碰存储")
    void saveTokenMissingParams() {
        Map<String, Object> result = service.saveToken(null, "token");

        assertEquals(false, result.get("success"));
        assertEquals("缺少必要参数", result.get("error"));
    }

    @Test
    @DisplayName("saveToken：成功时写入存储并返回成功")
    void saveTokenSuccess() {
        Map<String, Object> result = service.saveToken("C:/p", "token");

        assertEquals(true, result.get("success"));
        verify(gitAuthStore).saveToken("C:/p", "token");
    }

    @Test
    @DisplayName("saveToken：存储抛异常时转成 error 返回，不向上抛")
    void saveTokenFailureReturnsError() {
        doThrow(new IllegalStateException("加密失败")).when(gitAuthStore).saveToken("C:/p", "token");

        Map<String, Object> result = service.saveToken("C:/p", "token");

        assertEquals(false, result.get("success"));
        assertEquals("加密失败", result.get("error"));
    }

    @Test
    @DisplayName("hasToken / clearToken：只暴露布尔与成功标记")
    void hasAndClearToken() {
        when(gitAuthStore.hasToken("C:/p")).thenReturn(true);
        assertEquals(true, service.hasToken("C:/p").get("hasToken"));

        assertEquals(true, service.clearToken("C:/p").get("success"));
        verify(gitAuthStore).clearToken("C:/p");
    }
}