package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.vo.AccountStatsVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.service.impl.OnboardingServiceImpl;
import com.example.agentdeepseek.ops.support.AvatarStore;
import com.example.agentdeepseek.util.TokenStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 重置全部数据后与引导状态的联动（返工轮 v5）。
 *
 * <p>v5 起 {@code status} 是**纯读**：不再有 ST-4 推断、不再写 {@code sys_config}，
 * 因此 {@code onboarding.status} / {@code onboarding.completed-at} 两键被删除也不影响任何断言 ——
 * 本类只验证「重置后状态如实反映库实况」+「旧 token 立即失效」。</p>
 */
class ResetDataOnboardingTest {

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> {
            String name = m.getName();
            if ("toString".equals(name)) {
                return type.getSimpleName() + "$Stub";
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(p);
            }
            if ("equals".equals(name)) {
                return p == args[0];
            }
            Object r = handler.apply(name, args == null ? new Object[0] : args);
            if (r != null) {
                return r;
            }
            Class<?> rt = m.getReturnType();
            if (rt == int.class) {
                return 0;
            }
            if (rt == long.class) {
                return 0L;
            }
            if (rt == boolean.class) {
                return false;
            }
            return null;
        });
    }

    private OnboardingServiceImpl serviceAfterReset() {
        AccountStatsVO empty = new AccountStatsVO();
        empty.setReadyAdmins(0);
        empty.setDisabledAdmins(0);
        empty.setPasswordEmptyAdmins(0);
        empty.setTotalUsers(0);

        UserMapper mapper = proxy(UserMapper.class, (name, args) -> switch (name) {
            case "selectAccountStats" -> empty;
            case "selectById" -> Optional.empty();
            default -> null;
        });
        ProviderConfigService providers = proxy(ProviderConfigService.class,
                (name, args) -> "listEnabled".equals(name) ? List.of() : null);
        TokenAuthenticator authenticator = proxy(TokenAuthenticator.class, (name, args) -> null);
        AvatarStore avatarStore = new AvatarStore("target/test-avatars-reset");
        PlatformTransactionManager tx = proxy(PlatformTransactionManager.class,
                (name, args) -> "getTransaction".equals(name) ? new SimpleTransactionStatus() : null);
        return new OnboardingServiceImpl(mapper, providers, avatarStore, authenticator, tx);
    }

    @Test
    @DisplayName("重置后 status 如实反映：accountReady=false / NO_ACCOUNT / modelReady=false / [A2,O3]（纯读，可重复调）")
    void statusAfterReset() {
        OnboardingServiceImpl service = serviceAfterReset();
        OnboardingStatusVO first = service.getStatus(null);
        assertFalse(first.isAccountReady());
        assertEquals("NO_ACCOUNT", first.getAccountUnavailableReason());
        assertFalse(first.isModelReady());
        assertFalse(first.isLoggedIn());
        assertFalse(first.isAdminSession());
        assertEquals(List.of("A2", "O3"), first.getSessionSteps());

        OnboardingStatusVO second = service.getStatus(null);
        assertEquals(first.getAccountUnavailableReason(), second.getAccountUnavailableReason());
        assertFalse(second.isAccountReady());
    }

    @Test
    @DisplayName("重置第 3 段的 TokenStore.invalidateAll()：旧 token 立即失效")
    void tokensInvalidAfterReset() {
        TokenStore store = new TokenStore();
        Map<String, String> info = new HashMap<>();
        info.put("id", "1");
        info.put("username", "admin");
        info.put("role", "admin");
        store.saveToken("old-token", info);
        assertTrue(store.hasToken("old-token"));
        store.invalidateAll();
        assertFalse(store.hasToken("old-token"), "重置后旧 token 不得再有效");
    }
}
