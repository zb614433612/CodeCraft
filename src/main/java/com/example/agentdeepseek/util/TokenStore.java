package com.example.agentdeepseek.util;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 本地 Token 存储（基于 Caffeine 内嵌缓存，替代 Redis）
 * Token 和验证码均存储在本地内存中，支持自动过期
 */
@Slf4j
@Component
public class TokenStore {

    /** Token 过期时间（秒） */
    private static final long TOKEN_EXPIRE_SECONDS = 7200; // 2小时

    /** 验证码过期时间（秒） */
    private static final long CODE_EXPIRE_SECONDS = 60; // 1分钟

    /** 验证码缓存 */
    private final Cache<String, String> codeCache = Caffeine.newBuilder()
            .expireAfterWrite(CODE_EXPIRE_SECONDS, TimeUnit.SECONDS)
            .maximumSize(1000)
            .build();

    /** Token 用户信息缓存（key=token, value=Map<field, value>） */
    private final Cache<String, Map<String, String>> tokenCache = Caffeine.newBuilder()
            .expireAfterWrite(TOKEN_EXPIRE_SECONDS, TimeUnit.SECONDS)
            .maximumSize(10000)
            .build();

    /** userId → token 集合映射，用于修改密码/禁用用户时批量失效 token */
    private final Cache<Long, java.util.Set<String>> userIdTokenMap = Caffeine.newBuilder()
            .expireAfterWrite(TOKEN_EXPIRE_SECONDS, TimeUnit.SECONDS)
            .maximumSize(10000)
            .build();

    @PostConstruct
    public void init() {
        log.info("TokenStore 初始化完成（Caffeine 本地缓存），Token 过期={}s，验证码过期={}s",
                TOKEN_EXPIRE_SECONDS, CODE_EXPIRE_SECONDS);
    }

    // ==================== 验证码 ====================

    public void saveRandomCode(String username, String code) {
        codeCache.put(username, code);
    }

    public String getRandomCode(String username) {
        return codeCache.getIfPresent(username);
    }

    public void deleteRandomCode(String username) {
        codeCache.invalidate(username);
    }

    // ==================== Token ====================

    public void saveToken(String token, Map<String, String> userInfo) {
        // 值类型用 ConcurrentHashMap：改名后 updateUsername 会原地改 username（不重置过期时间，故意不用 put），
        // 而读侧 getTokenField 每请求都调且无同步 → HashMap 会构成数据竞争（ConcurrentHashMap 安全发布）
        Map<String, String> copy = new ConcurrentHashMap<>();
        if (userInfo != null) {
            userInfo.forEach((k, v) -> {
                if (k != null && v != null) {
                    copy.put(k, v);
                }
            });
        }
        tokenCache.put(token, copy);
        // 记录 userId → token 映射，用于批量失效
        String userIdStr = userInfo.get("id");
        if (userIdStr != null) {
            try {
                Long userId = Long.parseLong(userIdStr);
                java.util.Set<String> tokens = userIdTokenMap.getIfPresent(userId);
                if (tokens == null) {
                    tokens = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
                    userIdTokenMap.put(userId, tokens);
                }
                tokens.add(token);
            } catch (NumberFormatException e) {
                log.warn("无法解析 userId: {}", userIdStr);
            }
        }
    }

    public boolean hasToken(String token) {
        return tokenCache.getIfPresent(token) != null;
    }

    public String getTokenField(String token, String field) {
        Map<String, String> userInfo = tokenCache.getIfPresent(token);
        if (userInfo != null) {
            return userInfo.get(field);
        }
        return null;
    }

    /** 刷新 Token 过期时间（Caffeine 会自动处理，此方法保留兼容） */
    public void refreshToken(String token) {
        // Caffeine 在写入时自动重置过期时间，此处只需重新 put 即可刷新
        Map<String, String> userInfo = tokenCache.getIfPresent(token);
        if (userInfo != null) {
            tokenCache.put(token, userInfo);
        }
    }

    /**
     * 失效指定用户的所有 token（修改密码、禁用用户时调用）
     */
    public void invalidateUserTokens(Long userId) {
        java.util.Set<String> tokens = userIdTokenMap.getIfPresent(userId);
        if (tokens != null) {
            synchronized (tokens) {
                for (String token : tokens) {
                    tokenCache.invalidate(token);
                }
                tokens.clear();
            }
            userIdTokenMap.invalidate(userId);
            log.info("已失效用户 {} 的所有登录 token", userId);
        }
    }

    /**
     * 失效全部会话（重置全部数据时调用：sys_user 已清空，任何旧 token 都不应再有效）。
     *
     * <p>修的是一个真实漏洞：reset-data 只清表不清 TokenStore → 旧 token 仍能通过 validateToken，
     * filter 放行 + checkAdmin 读缓存里的 userRole=admin → 重置后旧 token 仍可调管理员接口。</p>
     */
    public void invalidateAll() {
        long count = tokenCache.estimatedSize();
        tokenCache.invalidateAll();
        userIdTokenMap.invalidateAll();
        log.info("已失效全部登录 token: {} 条", count);
    }

    /**
     * 同步会话里的 username 副本（改名成功后、事务提交之后调用）。
     *
     * <p>为什么 mutate 而不 {@code tokenCache.put}：put 会重置 {@code expireAfterWrite}（刷新会话寿命），
     * 改名不应该延寿；而 saveToken 存的是可变副本，原地改立即可见。</p>
     */
    public void updateUsername(Long userId, String newUsername) {
        if (userId == null || newUsername == null) {
            return;
        }
        java.util.Set<String> tokens = userIdTokenMap.getIfPresent(userId);
        if (tokens == null) {
            return;
        }
        synchronized (tokens) {
            for (String token : tokens) {
                Map<String, String> info = tokenCache.getIfPresent(token);
                if (info != null) {
                    info.put("username", newUsername);
                }
            }
        }
        log.info("已同步会话中的用户名: userId={}, tokens={}", userId, tokens.size());
    }

    public void deleteToken(String token) {
        // 同步清理 userIdTokenMap
        Map<String, String> userInfo = tokenCache.getIfPresent(token);
        if (userInfo != null) {
            String userIdStr = userInfo.get("id");
            if (userIdStr != null) {
                try {
                    Long userId = Long.parseLong(userIdStr);
                    java.util.Set<String> tokens = userIdTokenMap.getIfPresent(userId);
                    if (tokens != null) {
                        tokens.remove(token);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        tokenCache.invalidate(token);
    }
}
