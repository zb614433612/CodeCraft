package com.example.agentdeepseek.ops.acp.bridge;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 桥进程的一次性握手令牌（5 分钟 TTL）。
 *
 * <p>只在内存里；token <b>永不进日志</b>（AC-X1）。{@code bridge-enabled=false} 时本 bean 不创建。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "codecraft.acp.bridge-enabled", havingValue = "true")
public class AcpBridgeTokenStore {

    /** 令牌有效期：5 分钟（桥进程握手后立即使用） */
    public static final long TTL_MS = 5 * 60 * 1000L;

    private final Map<String, Long> tokens = new ConcurrentHashMap<>();

    /** 发一枚新令牌（顺手清掉过期的） */
    public String issue() {
        long now = System.currentTimeMillis();
        tokens.entrySet().removeIf(e -> e.getValue() < now);
        String token = UUID.randomUUID().toString().replace("-", "");
        tokens.put(token, now + TTL_MS);
        return token;
    }

    /** 校验令牌是否有效（未过期） */
    public boolean validate(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        Long expireAt = tokens.get(token);
        if (expireAt == null) {
            return false;
        }
        if (expireAt < System.currentTimeMillis()) {
            tokens.remove(token);
            return false;
        }
        return true;
    }

    /** 清空全部令牌（reset-data 时调用） */
    public void clear() {
        tokens.clear();
        log.info("[ACP] 已清空桥握手令牌");
    }
}
