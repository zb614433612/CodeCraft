package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.vo.AccountStatsVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.service.impl.OnboardingServiceImpl;
import com.example.agentdeepseek.ops.support.AvatarStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引导状态（返工轮 v5 · 04 §16.2.1）：{@code GET /api/onboarding/status} 只返 **6 字段**且**纯读**。
 *
 * <p>已删除的旧断言：ST-4 三态 / 一次性推断 / {@code complete} 幂等 / {@code needOnboarding} / {@code steps} /
 * {@code firstStep} / {@code onboardingStatus}（相关内容随契约收缩一起删）。</p>
 */
class OnboardingServiceTest {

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

    private OnboardingServiceImpl service(AccountStatsVO stats, List<ProviderConfig> providers) {
        UserMapper mapper = proxy(UserMapper.class, (name, args) -> switch (name) {
            case "selectAccountStats" -> stats;
            case "selectById" -> Optional.empty();
            default -> null;
        });
        ProviderConfigService providerService = proxy(ProviderConfigService.class,
                (name, args) -> "listEnabled".equals(name)
                        // 真实 listEnabled 会滤掉 enabled=0 的行，stub 也照这个语义
                        ? providers.stream()
                                .filter(p -> p.getEnabled() != null && p.getEnabled() == 1)
                                .toList()
                        : null);
        TokenAuthenticator authenticator = proxy(TokenAuthenticator.class, (name, args) -> null);
        AvatarStore avatarStore = new AvatarStore("target/test-avatars-service");
        PlatformTransactionManager tx = proxy(PlatformTransactionManager.class,
                (name, args) -> "getTransaction".equals(name) ? new SimpleTransactionStatus() : null);
        return new OnboardingServiceImpl(mapper, providerService, avatarStore, authenticator, tx);
    }

    private static AccountStatsVO stats(int ready, int disabled, int pwdEmpty, int total) {
        AccountStatsVO vo = new AccountStatsVO();
        vo.setReadyAdmins(ready);
        vo.setDisabledAdmins(disabled);
        vo.setPasswordEmptyAdmins(pwdEmpty);
        vo.setTotalUsers(total);
        return vo;
    }

    private static ProviderConfig provider(String code, String baseUrl, String apiKey, int enabled) {
        ProviderConfig p = new ProviderConfig();
        p.setCode(code);
        p.setBaseUrl(baseUrl);
        p.setApiKey(apiKey);
        p.setEnabled(enabled);
        // modelReady 还要求「有默认模型或模型清单」（computeModelReady 第三个条件）
        p.setDefaultModel("m1");
        return p;
    }

    @Test
    @DisplayName("全新库：accountReady=false / NO_ACCOUNT / modelReady=false / sessionSteps=[A2,O3]")
    void freshInstall() {
        OnboardingStatusVO vo = service(stats(0, 0, 0, 0), List.of()).getStatus(null);
        assertFalse(vo.isAccountReady());
        assertEquals("NO_ACCOUNT", vo.getAccountUnavailableReason());
        assertFalse(vo.isModelReady());
        assertFalse(vo.isLoggedIn());
        assertFalse(vo.isAdminSession());
        assertEquals(List.of("A2", "O3"), vo.getSessionSteps());
    }

    @Test
    @DisplayName("accountUnavailableReason 三成因与优先级：ADMIN_DISABLED > ADMIN_PASSWORD_EMPTY > NO_ADMIN_ROLE")
    void unavailableReasonPriority() {
        assertEquals("ADMIN_DISABLED",
                service(stats(0, 1, 1, 1), List.of()).getStatus(null).getAccountUnavailableReason());
        assertEquals("ADMIN_PASSWORD_EMPTY",
                service(stats(0, 0, 1, 1), List.of()).getStatus(null).getAccountUnavailableReason());
        assertEquals("NO_ADMIN_ROLE",
                service(stats(0, 0, 0, 2), List.of()).getStatus(null).getAccountUnavailableReason());
    }

    @Test
    @DisplayName("accountReady=true 时 reason 恒为 NONE")
    void reasonNoneWhenReady() {
        OnboardingStatusVO vo = service(stats(1, 0, 0, 1), List.of()).getStatus(null);
        assertTrue(vo.isAccountReady());
        assertEquals("NONE", vo.getAccountUnavailableReason());
    }

    @Test
    @DisplayName("modelReady：正常 provider → true；enabled=0 / 空 baseUrl / 非 ollama 空 key / **** 掩码 → false")
    void modelReadyBranches() {
        assertTrue(service(stats(1, 0, 0, 1),
                List.of(provider("deepseek", "https://api.deepseek.com/v1", "sk-real", 1)))
                .getStatus(null).isModelReady(), "正常 provider 应 modelReady");
        assertFalse(service(stats(1, 0, 0, 1),
                List.of(provider("deepseek", "https://api.deepseek.com/v1", "sk-real", 0)))
                .getStatus(null).isModelReady(), "enabled=0 不算可用");
        assertFalse(service(stats(1, 0, 0, 1),
                List.of(provider("deepseek", "", "sk-real", 1)))
                .getStatus(null).isModelReady(), "baseUrl 为空不算可用");
        assertFalse(service(stats(1, 0, 0, 1),
                List.of(provider("deepseek", "https://api.deepseek.com/v1", "", 1)))
                .getStatus(null).isModelReady(), "非 ollama 空 key 不算可用");
        assertFalse(service(stats(1, 0, 0, 1),
                List.of(provider("deepseek", "https://api.deepseek.com/v1", "****", 1)))
                .getStatus(null).isModelReady(), "**** 掩码不算 key");
    }

    @Test
    @DisplayName("ollama 免 key（baseUrl 非空即可）→ modelReady=true")
    void ollamaWithoutKey() {
        OnboardingStatusVO vo = service(stats(1, 0, 0, 1),
                List.of(provider("ollama", "http://localhost:11434/v1", "", 1))).getStatus(null);
        assertTrue(vo.isModelReady(), "ollama 免 apiKey");
    }

    @Test
    @DisplayName("status 是纯读：连续调用 2 次结果一致（不再有 sys_config 写路径）")
    void statusIsPureRead() {
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1),
                List.of(provider("deepseek", "https://api.deepseek.com/v1", "sk-real", 1)));
        OnboardingStatusVO a = service.getStatus(null);
        OnboardingStatusVO b = service.getStatus(null);
        assertEquals(a.isAccountReady(), b.isAccountReady());
        assertEquals(a.isModelReady(), b.isModelReady());
        assertEquals(a.getSessionSteps(), b.getSessionSteps());
    }
}
