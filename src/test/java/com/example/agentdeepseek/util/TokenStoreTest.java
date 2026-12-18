package com.example.agentdeepseek.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code TokenStore} 新增能力测试：{@code invalidateAll()} 与 {@code updateUsername(...)}。
 *
 * <p>两者都是本需求的新增修复点：</p>
 * <ul>
 *   <li>{@code invalidateAll} —— 重置全部数据后旧 token 必须失效（否则旧 token 仍能调管理员接口）；</li>
 *   <li>{@code updateUsername} —— 改名后会话里的 username 副本要跟着变，否则侧栏 / {@code /user/current} 还是旧名。</li>
 * </ul>
 */
class TokenStoreTest {

    private static Map<String, String> userInfo(Long id, String username, String role) {
        Map<String, String> info = new HashMap<>();
        info.put("id", String.valueOf(id));
        info.put("username", username);
        info.put("nickname", username);
        info.put("role", role);
        return info;
    }

    @Test
    @DisplayName("updateUsername：username 副本更新，id/role 不变")
    void updateUsernameKeepsOtherFields() {
        TokenStore store = new TokenStore();
        store.saveToken("tok-1", userInfo(7L, "alice", "admin"));

        store.updateUsername(7L, "alice-new");

        assertEquals("alice-new", store.getTokenField("tok-1", "username"));
        assertEquals("7", store.getTokenField("tok-1", "id"));
        assertEquals("admin", store.getTokenField("tok-1", "role"));
    }

    @Test
    @DisplayName("updateUsername：同一用户多个会话全部同步")
    void updateUsernameSyncsAllTokens() {
        TokenStore store = new TokenStore();
        store.saveToken("tok-a", userInfo(9L, "bob", "admin"));
        store.saveToken("tok-b", userInfo(9L, "bob", "admin"));

        store.updateUsername(9L, "bobby");

        assertEquals("bobby", store.getTokenField("tok-a", "username"));
        assertEquals("bobby", store.getTokenField("tok-b", "username"));
    }

    @Test
    @DisplayName("updateUsername：userId 无会话 / 参数为 null 时静默返回")
    void updateUsernameTolerant() {
        TokenStore store = new TokenStore();
        assertDoesNotThrow(() -> store.updateUsername(12345L, "nobody"));
        assertDoesNotThrow(() -> store.updateUsername(null, "x"));
        assertDoesNotThrow(() -> store.updateUsername(1L, null));
    }

    @Test
    @DisplayName("invalidateAll：全部 token 失效（重置全部数据后旧会话不可再用）")
    void invalidateAllKillsEveryToken() {
        TokenStore store = new TokenStore();
        store.saveToken("tok-1", userInfo(1L, "admin", "admin"));
        store.saveToken("tok-2", userInfo(2L, "user", "user"));
        assertTrue(store.hasToken("tok-1"));
        assertTrue(store.hasToken("tok-2"));

        store.invalidateAll();

        assertFalse(store.hasToken("tok-1"));
        assertFalse(store.hasToken("tok-2"));
        assertNull(store.getTokenField("tok-1", "username"));
    }

    @Test
    @DisplayName("saveToken：值里带 null 不抛（ConcurrentHashMap 不接受 null 值）")
    void saveTokenToleratesNullValues() {
        TokenStore store = new TokenStore();
        Map<String, String> info = userInfo(3L, "carol", "user");
        info.put("nickname", null);

        assertDoesNotThrow(() -> store.saveToken("tok-3", info));
        assertEquals("carol", store.getTokenField("tok-3", "username"));
        assertNull(store.getTokenField("tok-3", "nickname"));
    }
}
