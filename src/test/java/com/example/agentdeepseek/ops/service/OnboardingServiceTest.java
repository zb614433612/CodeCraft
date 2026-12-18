package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.model.vo.AccountStatsVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.service.impl.OnboardingServiceImpl;
import com.example.agentdeepseek.ops.support.AvatarStore;
import com.example.agentdeepseek.ops.support.BizException;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code OnboardingServiceImpl#getStatus} 的判定测试（不连数据库，依赖全部用桩）。
 *
 * <p>覆盖：三态显式分支（未写入 = 键不存在）、ST-4 一次性推断「写一次即固定」、
 * accountReady 四成因、modelReady 六个分支、S-05 写库失败不 500、complete 幂等与 40301。</p>
 */
class OnboardingServiceTest {

    // ==================== 桩 ====================

    private static final class FakeConfig implements ConfigService {
        final Map<String, String> values = new HashMap<>();
        String failOnKey;

        @Override
        public String getValue(String key) {
            return values.get(key);
        }

        @Override
        public void setValue(String key, String value) {
            if (key.equals(failOnKey)) {
                throw new IllegalStateException("模拟写库失败: " + key);
            }
            values.put(key, value);
        }
    }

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

    private static AccountStatsVO stats(int ready, int disabled, int passwordEmpty, int total) {
        AccountStatsVO vo = new AccountStatsVO();
        vo.setReadyAdmins(ready);
        vo.setDisabledAdmins(disabled);
        vo.setPasswordEmptyAdmins(passwordEmpty);
        vo.setTotalUsers(total);
        return vo;
    }

    private static ProviderConfig provider(String baseUrl, String apiKey, String defaultModel, String modelList,
                                           String code, String requestTemplate) {
        ProviderConfig p = new ProviderConfig();
        p.setBaseUrl(baseUrl);
        p.setApiKey(apiKey);
        p.setDefaultModel(defaultModel);
        p.setModelList(modelList);
        p.setCode(code);
        p.setRequestTemplate(requestTemplate);
        return p;
    }

    private static User user(Long id, String role, int status) {
        User u = new User();
        u.setId(id);
        u.setUsername("someone");
        u.setRole(role);
        u.setStatus(status);
        return u;
    }

    private static String join(List<String> steps) {
        return String.join(",", steps);
    }

    private static PlatformTransactionManager noopTxManager() {
        return proxy(PlatformTransactionManager.class, (name, args) -> {
            if ("getTransaction".equals(name)) {
                return new SimpleTransactionStatus();
            }
            return null;
        });
    }

    private OnboardingServiceImpl service(AccountStatsVO stats, List<ProviderConfig> providers, FakeConfig config,
                                          User sessionUser, Long tokenUserId) {
        UserMapper mapper = proxy(UserMapper.class, (name, args) -> switch (name) {
            case "selectAccountStats" -> stats;
            case "countReadyAdmins" -> stats == null || stats.getReadyAdmins() == null ? 0 : stats.getReadyAdmins();
            case "countByUsernameIgnoreCase" -> 0;
            case "selectById" -> Optional.ofNullable(sessionUser);
            default -> null;
        });
        ProviderConfigService providerService = proxy(ProviderConfigService.class,
                (name, args) -> "listEnabled".equals(name) ? providers : null);
        TokenAuthenticator authenticator = proxy(TokenAuthenticator.class,
                (name, args) -> "validateToken".equals(name) ? tokenUserId : null);
        AvatarStore avatarStore = new AvatarStore("target/test-avatars-onboarding");
        return new OnboardingServiceImpl(mapper, config, providerService, avatarStore, authenticator, noopTxManager());
    }

    private static List<ProviderConfig> oneReadyProvider() {
        return List.of(provider("https://api.example.com/v1", "sk-real-key", "gpt-4o-mini", null, "openai", "openai"));
    }

    // ==================== 三态 + ST-4 ====================

    @Test
    @DisplayName("未写入 + 账号模型齐全 → 写 completed，needOnboarding=false，steps 按真值表第 2 行")
    void unwrittenAndReadyWritesCompleted() {
        FakeConfig config = new FakeConfig();
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("COMPLETED", vo.getOnboardingStatus());
        assertFalse(vo.isNeedOnboarding());
        assertTrue(vo.isAccountReady());
        assertTrue(vo.isModelReady());
        assertEquals("completed", config.values.get(OnboardingService.KEY_STATUS));
        assertNotNull(config.values.get(OnboardingService.KEY_COMPLETED_AT), "completed 时写审计时间");
        assertEquals("S4a,S5,S6", join(vo.getSteps()), "无会话 → S4a 插在首位（第 2 行）");
        assertEquals("S4a", vo.getFirstStep());
        assertEquals(List.of("S4", "S5", "S6"), vo.getSessionSteps());
    }

    @Test
    @DisplayName("未写入 + 无账号 → 写 notCompleted，steps 全量（第 9 行），reason=NO_ACCOUNT")
    void unwrittenAndNoAccountWritesNotCompleted() {
        FakeConfig config = new FakeConfig();
        OnboardingServiceImpl service = service(stats(0, 0, 0, 0), List.of(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("NOT_COMPLETED", vo.getOnboardingStatus());
        assertTrue(vo.isNeedOnboarding());
        assertEquals("notCompleted", config.values.get(OnboardingService.KEY_STATUS));
        assertNull(config.values.get(OnboardingService.KEY_COMPLETED_AT));
        assertEquals("S1,S2,S3,S4,S5,S6", join(vo.getSteps()));
        assertEquals("S1", vo.getFirstStep());
        assertEquals("NO_ACCOUNT", vo.getAccountUnavailableReason());
    }

    @Test
    @DisplayName("已 completed 且无模型 → 不再改写（ST-6），needOnboarding=false，steps 第 4 行")
    void completedNotRewritten() {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "completed");
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), List.of(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("COMPLETED", vo.getOnboardingStatus());
        assertFalse(vo.isNeedOnboarding(), "completed 后删光 Provider 也不回引导页（ST-6）");
        assertEquals("completed", config.values.get(OnboardingService.KEY_STATUS), "不许自动改写");
        assertEquals("S4a,S4,S5,S6", join(vo.getSteps()));
        assertEquals("S4a", vo.getFirstStep());
    }

    @Test
    @DisplayName("已 notCompleted 且账号模型齐全 → 不自动改成 completed（ST-4 写一次即固定）")
    void notCompletedNotAutoCompleted() {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "notCompleted");
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("NOT_COMPLETED", vo.getOnboardingStatus());
        assertTrue(vo.isNeedOnboarding());
        assertEquals("notCompleted", config.values.get(OnboardingService.KEY_STATUS), "键已存在就不再改写");
    }

    @Test
    @DisplayName("值无法识别 → 按未写入处理并覆盖")
    void unrecognizedValueIsTreatedAsUnwritten() {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "weird-value");
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("COMPLETED", vo.getOnboardingStatus());
        assertEquals("completed", config.values.get(OnboardingService.KEY_STATUS), "脏值被覆盖成推断结果");
    }

    @Test
    @DisplayName("accountUnavailableReason 四值 + 优先级")
    void unavailableReasonMatrix() {
        String notCompleted = "notCompleted";
        assertEquals("ADMIN_DISABLED", reasonWithStats(stats(0, 1, 1, 5), notCompleted));
        assertEquals("ADMIN_PASSWORD_EMPTY", reasonWithStats(stats(0, 0, 1, 5), notCompleted));
        assertEquals("NO_ADMIN_ROLE", reasonWithStats(stats(0, 0, 0, 5), notCompleted));
        assertEquals("NO_ACCOUNT", reasonWithStats(stats(0, 0, 0, 0), notCompleted));
        assertEquals("NONE", reasonWithStats(stats(1, 0, 0, 1), notCompleted));
    }

    private String reasonWithStats(AccountStatsVO stats, String statusValue) {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, statusValue);
        return service(stats, List.of(), config, null, null).getStatus(null).getAccountUnavailableReason();
    }

    // ==================== modelReady ====================

    @Test
    @DisplayName("modelReady 六个分支（只看 Provider 自身 key，含 ollama 免 key）")
    void modelReadyBranches() {
        assertTrue(modelReadyOf(provider("http://localhost:11434/v1", null, "llama3", null, "ollama", "ollama")),
                "ollama + 无 key + 有 defaultModel → true");
        assertFalse(modelReadyOf(provider("https://api.example.com/v1", null, "gpt-4o", null, "openai", "openai")),
                "无 key 且非 ollama → false");
        assertFalse(modelReadyOf(provider("   ", "sk-key", "gpt-4o", null, "openai", "openai")),
                "baseUrl 空 → false");
        assertTrue(modelReadyOf(provider("https://api.example.com/v1", "sk-key", null, "[\"a\",\"b\"]", "openai", "openai")),
                "defaultModel 空但 modelList 有模型 → true");
        assertFalse(modelReadyOf(provider("https://api.example.com/v1", "sk-key", null, "[]", "openai", "openai")),
                "defaultModel 与 modelList 都空 → false");
        assertFalse(modelReadyOf(provider("https://api.example.com/v1", "****", "gpt-4o", null, "openai", "openai")),
                "脱敏占位 **** 不算 key（非 ollama）→ false");
    }

    private boolean modelReadyOf(ProviderConfig provider) {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "notCompleted");
        return service(stats(1, 0, 0, 1), List.of(provider), config, null, null).getStatus(null).isModelReady();
    }

    // ==================== S-05 写库失败 ====================

    @Test
    @DisplayName("S-05：推断写库失败不让 status 失败，仍返回推断值")
    void statusWriteFailureIsSwallowed() {
        FakeConfig config = new FakeConfig();
        config.failOnKey = OnboardingService.KEY_STATUS;
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("COMPLETED", vo.getOnboardingStatus());
        assertFalse(vo.isNeedOnboarding());
        assertNull(config.values.get(OnboardingService.KEY_STATUS), "写失败 → 键仍未写入");
    }

    @Test
    @DisplayName("S-05：completed-at 写失败不影响 onboarding.status 落盘")
    void completedAtFailureDoesNotAffectStatus() {
        FakeConfig config = new FakeConfig();
        config.failOnKey = OnboardingService.KEY_COMPLETED_AT;
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, null, null);

        OnboardingStatusVO vo = service.getStatus(null);

        assertEquals("COMPLETED", vo.getOnboardingStatus());
        assertEquals("completed", config.values.get(OnboardingService.KEY_STATUS), "status 仍应落盘");
        assertNull(config.values.get(OnboardingService.KEY_COMPLETED_AT));
    }

    // ==================== 会话态 ====================

    @Test
    @DisplayName("会话态：管理员会话 → loggedIn/adminSession，steps 用「有会话」行")
    void adminSession() {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "notCompleted");
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, user(1L, "admin", 1), 1L);

        OnboardingStatusVO vo = service.getStatus("any-token");

        assertTrue(vo.isLoggedIn());
        assertTrue(vo.isAdminSession());
        assertEquals("S5,S6", join(vo.getSteps()), "有会话不插 S4a（真值表第 5 行）");
        assertEquals("S5", vo.getFirstStep());
    }

    @Test
    @DisplayName("会话态：token 对应的用户被禁用 → loggedIn=false（DB 为准，不信 token 快照）")
    void disabledUserIsNotLoggedIn() {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "notCompleted");
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, user(1L, "admin", 0), 1L);

        OnboardingStatusVO vo = service.getStatus("any-token");

        assertFalse(vo.isLoggedIn());
        assertFalse(vo.isAdminSession());
    }

    // ==================== complete ====================

    @Test
    @DisplayName("complete：幂等，连调两次都成功；写过 onboarding.status=completed")
    void completeIsIdempotent() {
        FakeConfig config = new FakeConfig();
        config.values.put(OnboardingService.KEY_STATUS, "notCompleted");
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, user(1L, "admin", 1), 1L);

        assertEquals("COMPLETED", service.complete(1L).getOnboardingStatus());
        assertEquals("COMPLETED", service.complete(1L).getOnboardingStatus(), "重复调用必须幂等成功");
        assertEquals("completed", config.values.get(OnboardingService.KEY_STATUS));
        assertNotNull(config.values.get(OnboardingService.KEY_COMPLETED_AT));
    }

    @Test
    @DisplayName("complete：非管理员会话 → BizException 40301")
    void completeRequiresAdminSession() {
        FakeConfig config = new FakeConfig();
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, user(2L, "user", 1), 2L);

        BizException e = assertThrows(BizException.class, () -> service.complete(2L));
        assertEquals(40301, e.getCode());
    }

    @Test
    @DisplayName("complete：用户不存在 → 40301（不静默成功）")
    void completeWithMissingUser() {
        FakeConfig config = new FakeConfig();
        OnboardingServiceImpl service = service(stats(1, 0, 0, 1), oneReadyProvider(), config, null, null);

        BizException e = assertThrows(BizException.class, () -> service.complete(999L));
        assertEquals(40301, e.getCode());
    }
}
