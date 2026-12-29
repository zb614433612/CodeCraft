package com.example.agentdeepseek.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 匿名白名单（{@code EXCLUDE_PATHS}）の 5 条锁死断言。
 *
 * <p>为什么必须锁：{@code isExcludedPath} 的匹配规则是「精确命中 或 路径段前缀」，
 * 一旦有人把 {@code /api/onboarding} 这类<b>前缀</b>加进白名单，
 * {@code /api/onboarding/complete}（需管理员会话）会被一起放行 → 完成标记可被未登录请求写入。
 * 引导的两个匿名端点只能以<b>叶子路径</b>加入。</p>
 */
class TokenAuthenticationFilterTest {

    @Test
    @DisplayName("引导状态端点匿名可达")
    void statusIsExcluded() {
        assertTrue(TokenAuthenticationFilter.isExcludedPath("/api/onboarding/status"));
    }

    @Test
    @DisplayName("引导建号端点匿名可达")
    void bootstrapAccountIsExcluded() {
        assertTrue(TokenAuthenticationFilter.isExcludedPath("/api/onboarding/bootstrap-account"));
    }

    @Test
    @DisplayName("引导完成端点必须鉴权（绝不能被白名单命中）")
    void completeIsNotExcluded() {
        assertFalse(TokenAuthenticationFilter.isExcludedPath("/api/onboarding/complete"));
    }

    @Test
    @DisplayName("路径穿越不能绕过：/api/onboarding/status/../complete 规范化为 /api/onboarding/complete")
    void traversalCannotBypass() {
        assertFalse(TokenAuthenticationFilter.isExcludedPath("/api/onboarding/status/../complete"));
    }

    @Test
    @DisplayName("白名单不得出现 /api/onboarding 这种通用前缀条目")
    void prefixEntryMustNotExist() {
        assertFalse(TokenAuthenticationFilter.isExcludedPath("/api/onboarding"));
        assertFalse(TokenAuthenticationFilter.isExcludedPath("/api/onboarding-x"));
    }

    @Test
    @DisplayName("既有白名单不回归：登录、随机码、头像读取仍匿名")
    void existingEntriesKeepWorking() {
        assertTrue(TokenAuthenticationFilter.isExcludedPath("/api/user/login"));
        assertTrue(TokenAuthenticationFilter.isExcludedPath("/api/user/random-code"));
        assertTrue(TokenAuthenticationFilter.isExcludedPath("/api/avatar/file/abc.png"));
        assertFalse(TokenAuthenticationFilter.isExcludedPath("/api/user/login-logs"));
    }

    @Test
    @DisplayName("媒体流白名单：仅带票据的流端点匿名，票据申请端点必须鉴权")
    void mediaStreamTicketBoundary() {
        assertTrue(TokenAuthenticationFilter.isExcludedPath("/api/media/stream/abc123"));
        assertFalse(TokenAuthenticationFilter.isExcludedPath("/api/media/ticket"));
    }
}
