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
 * 重置全部数据后的引导状态联动（05 §7.1，评审 P-06）。
 *
 * <p><b>断言顺序必须写死</b>：`getStatus()` 首次调用会**幂等写一次** `sys_config`（S-05 的推断写）。
 * 所以「重置后 sys_config 只剩 deepseek_api_key」这条断言必须在**调用 getStatus() 之前**做，
 * 调过之后再断言行数就会变成 2 —— 顺序一乱用例就会莫名变红。这里拆成两个用例，各建各的状态。</p>
 *
 * <p>本用例用桩模拟 reset-data 的 DB 效果（`sys_config` 整表清空后只回填 `deepseek_api_key`，
 * `sys_user` 清空）；真实 `SystemController.resetData` 的端到端验证留 08（E-14）。</p>
 */
class ResetDataOnboardingTest {

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
            String name = method.getName();
            if ("toString".equals(name)) {
                return type.getSimpleName() + "$Stub";
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(p);
            }
            if ("equals".equals(name)) {
                return p == args[0];
            }
            Object result = handler.apply(name, args == null ? new Object[0] : args);
            if (result != null) {
                return result;
            }
            Class<?> rt = method.getReturnType();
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

    private static final class FakeConfig implements ConfigService {
        final Map<String, String> values = new HashMap<>();

        @Override
        public String getValue(String key) {
            return values.get(key);
        }

        @Override
        public void setValue(String key, String value) {
            values.put(key, value);
        }
    }

    /** 重置后的库状态：sys_user 空 → accountReady=false；sys_config 只有 deepseek_api_key */
    private OnboardingServiceImpl serviceAfterReset(FakeConfig config) {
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
        return new OnboardingServiceImpl(mapper, config, providers, avatarStore, authenticator, tx);
    }

    @Test
    @DisplayName("用例①（**不得先调 getStatus**）：重置后 sys_config 只剩 deepseek_api_key 一行，旧 token 已失效")
    void afterReset_configHasOnlyFactoryRowAndTokensAreGone() {
        FakeConfig config = new FakeConfig();
        // 模拟 reset-data：sys_config 整表清空 → 只回填出厂那一行
        config.values.put("deepseek_api_key", "");
        assertEquals(1, config.values.size(), "重置后 sys_config 应只剩 deepseek_api_key 一行");
        assertTrue(config.values.containsKey("deepseek_api_key"));
        assertFalse(config.values.containsKey(OnboardingService.KEY_STATUS), "onboarding.status 键必须消失（= 未写入）");

        // 重置第 3 段会调用 TokenStore.invalidateAll()：旧 token 立刻失效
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

    @Test
    @DisplayName("用例②：getStatus() 之后 sys_config 变成两行（写入 notCompleted），steps 为真值表第 9 行")
    void statusAfterResetInfersNotCompleted() {
        FakeConfig config = new FakeConfig();
        config.values.put("deepseek_api_key", "");
        OnboardingServiceImpl service = serviceAfterReset(config);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("NOT_COMPLETED", vo.getOnboardingStatus());
        assertTrue(vo.isNeedOnboarding());
        assertFalse(vo.isAccountReady());
        assertEquals("NO_ACCOUNT", vo.getAccountUnavailableReason());
        assertEquals("S1,S2,S3,S4,S5,S6", String.join(",", vo.getSteps()));
        assertEquals("S1", vo.getFirstStep());

        // 断言顺序：调用过 getStatus() 之后行数 = 2（deepseek_api_key + 推断写入的 onboarding.status）
        assertEquals(2, config.values.size(), "getStatus() 之后 sys_config 应为 2 行");
        assertEquals("notCompleted", config.values.get(OnboardingService.KEY_STATUS));
        assertEquals(null, config.values.get(OnboardingService.KEY_COMPLETED_AT), "未完成时不写 completed-at");

        // 再调一次仍为 2 行（写一次即固定，不会重复堆键）
        service.getStatus(null);
        assertEquals(2, config.values.size());
    }
}
