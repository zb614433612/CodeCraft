package com.example.agentdeepseek.ops.service.impl;

import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.model.vo.AccountStatsVO;
import com.example.agentdeepseek.ops.model.vo.BootstrapAccountVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.service.OnboardingService;
import com.example.agentdeepseek.ops.support.AvatarStore;
import com.example.agentdeepseek.ops.support.BizException;
import com.example.agentdeepseek.ops.support.OnboardingCredentials;
import com.example.agentdeepseek.util.Md5Util;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 引导状态服务实现（只读状态判定 + 引导期建号）。
 *
 * <p><b>返工轮 v5（04 §16.2）</b>：{@code status} 变成<b>纯读</b> —— 不再读写 {@code sys_config}
 * （ST-4 一次性推断与 {@code onboarding.status/onboarding.completed-at} 两个键已废弃），
 * 因此也<b>不再需要 {@code ConfigService} 与状态串行锁</b>；{@code complete} 端点已删除。</p>
 *
 * <p><b>并发约定</b>：本系统是单实例进程（{@code TokenStore} 本身是进程内 Caffeine），
 * 因此进程内 {@link ReentrantLock} 等价于全局互斥。若将来多实例，需改为
 * {@code SELECT ... FOR UPDATE} 或 DB 唯一约束式插入。</p>
 *
 * <p><b>锁位置</b>：建号互斥锁<b>必须包在事务外层</b>（用 {@link TransactionTemplate} 显式开事务）——
 * 写在 {@code @Transactional} 方法体里会在提交前释放锁，两个线程仍可能各建一个管理员。</p>
 */
@Service
@Slf4j
public class OnboardingServiceImpl implements OnboardingService {

    private static final String TEMPLATE_OLLAMA = "ollama";
    private static final String MASKED_KEY = "****";

    private final UserMapper userMapper;
    private final ProviderConfigService providerConfigService;
    private final AvatarStore avatarStore;
    private final TokenAuthenticator tokenAuthenticator;
    private final TransactionTemplate txTemplate;

    /** 建号互斥锁（包在事务外层） */
    private final ReentrantLock bootstrapLock = new ReentrantLock();

    public OnboardingServiceImpl(UserMapper userMapper,
                                 ProviderConfigService providerConfigService,
                                 AvatarStore avatarStore,
                                 TokenAuthenticator tokenAuthenticator,
                                 PlatformTransactionManager transactionManager) {
        this.userMapper = userMapper;
        this.providerConfigService = providerConfigService;
        this.avatarStore = avatarStore;
        this.tokenAuthenticator = tokenAuthenticator;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    // ==================== 聚合状态（纯读，6 字段） ====================

    @Override
    public OnboardingStatusVO getStatus(String token) {
        AccountStatsVO stats = userMapper.selectAccountStats();
        boolean accountReady = intOf(stats == null ? null : stats.getReadyAdmins()) > 0;
        boolean modelReady = computeModelReady();
        Session session = resolveSession(token);

        OnboardingStatusVO vo = new OnboardingStatusVO();
        vo.setAccountReady(accountReady);
        vo.setAccountUnavailableReason(resolveUnavailableReason(stats, accountReady));
        vo.setModelReady(modelReady);
        vo.setLoggedIn(session.loggedIn);
        vo.setAdminSession(session.admin);
        vo.setSessionSteps(OnboardingService.SESSION_STEPS);
        return vo;
    }

    /**
     * 会话态：以 DB 为准（不信 token 里的 role/status 快照）。
     */
    private Session resolveSession(String token) {
        if (token == null || token.isBlank()) {
            return Session.NONE;
        }
        Long userId = tokenAuthenticator.validateToken(token);
        if (userId == null) {
            return Session.NONE;
        }
        User user = userMapper.selectById(userId).orElse(null);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            return Session.NONE;
        }
        return "admin".equals(user.getRole()) ? Session.ADMIN : Session.USER;
    }

    /**
     * modelReady：只看 Provider 自身（不看 sys_config['deepseek_api_key'] 兜底，W-3 定死）。
     * 显式排除脱敏占位 {@code "****"}（AS-5）。
     */
    private boolean computeModelReady() {
        List<ProviderConfig> providers = providerConfigService.listEnabled();
        if (providers == null || providers.isEmpty()) {
            return false;
        }
        for (ProviderConfig p : providers) {
            if (p == null || isBlank(p.getBaseUrl())) {
                continue;
            }
            String key = safeTrim(p.getApiKey());
            boolean hasKey = !key.isEmpty() && !MASKED_KEY.equals(key);
            boolean isOllama = TEMPLATE_OLLAMA.equalsIgnoreCase(safeTrim(p.getRequestTemplate()))
                    || TEMPLATE_OLLAMA.equalsIgnoreCase(safeTrim(p.getCode()));
            if (!hasKey && !isOllama) {
                continue;
            }
            if (!safeTrim(p.getDefaultModel()).isEmpty() || firstModel(p.getModelList()) != null) {
                return true;
            }
        }
        return false;
    }

    /** 从 modelList（JSON 数组串或逗号分隔串）取第一个非空模型名 */
    private String firstModel(String modelList) {
        if (isBlank(modelList)) {
            return null;
        }
        String s = modelList.trim();
        if (s.startsWith("[")) {
            s = s.substring(1);
        }
        if (s.endsWith("]")) {
            s = s.substring(0, s.length() - 1);
        }
        for (String part : s.split(",")) {
            String model = part.trim().replace("\"", "").replace("'", "").trim();
            if (!model.isEmpty()) {
                return model;
            }
        }
        return null;
    }

    private String resolveUnavailableReason(AccountStatsVO stats, boolean accountReady) {
        if (accountReady) {
            return "NONE";
        }
        if (intOf(stats == null ? null : stats.getDisabledAdmins()) > 0) {
            return "ADMIN_DISABLED";
        }
        if (intOf(stats == null ? null : stats.getPasswordEmptyAdmins()) > 0) {
            return "ADMIN_PASSWORD_EMPTY";
        }
        return intOf(stats == null ? null : stats.getTotalUsers()) > 0 ? "NO_ADMIN_ROLE" : "NO_ACCOUNT";
    }

    // ==================== 引导期建号 ====================

    @Override
    public BootstrapAccountVO bootstrapAccount(String username, String password, MultipartFile avatar) {
        String uname = username == null ? "" : username.trim();
        boolean hasAvatar = avatar != null && !avatar.isEmpty();
        log.info("[onboarding] 建号请求: username={}, hasAvatar={}", uname, hasAvatar);

        // ★ 补偿删除需要的 URL 必须声明在 lambda 之外（否则 catch 里引用不到）
        AtomicReference<String> savedAvatarUrl = new AtomicReference<>();
        AtomicReference<BootstrapAccountVO> created = new AtomicReference<>();

        bootstrapLock.lock();
        try {
            txTemplate.executeWithoutResult(status -> created.set(insertAdmin(uname, password, avatar, savedAvatarUrl)));
        } catch (Exception e) {
            String url = savedAvatarUrl.get();
            if (url != null) {
                avatarStore.deleteByUrl(url);
            }
            if (e instanceof DuplicateKeyException) {
                throw new BizException(40902, "该用户名已被占用");
            }
            throw e;
        } finally {
            bootstrapLock.unlock();
        }
        log.info("[onboarding] 建号成功: username={}, hasAvatar={}", uname, savedAvatarUrl.get() != null);
        return created.get();
    }

    /**
     * 建号事务体：唯一拒绝条件 = 已存在可用管理员（40901）。
     *
     * <p>客户端无法影响 {@code role/status/nickname}（服务端强制），不接受 id、不做 UPDATE。</p>
     */
    private BootstrapAccountVO insertAdmin(String uname, String password, MultipartFile avatar,
                                           AtomicReference<String> savedAvatarUrl) {
        if (userMapper.countReadyAdmins() > 0) {
            throw new BizException(40901, "本机已存在管理员账号");
        }
        String error = OnboardingCredentials.validateUsername(uname);
        if (error == null) {
            error = OnboardingCredentials.validatePassword(password, uname);
        }
        if (error != null) {
            throw new BizException(40001, error);
        }
        if (userMapper.countByUsernameIgnoreCase(uname, null) > 0) {
            throw new BizException(40902, "该用户名已被占用");
        }

        String avatarUrl = null;
        if (avatar != null && !avatar.isEmpty()) {
            try {
                avatarUrl = avatarStore.save(avatar);
            } catch (IllegalArgumentException e) {
                throw new BizException(40002, e.getMessage());
            }
            savedAvatarUrl.set(avatarUrl);
        }

        User user = new User();
        user.setUsername(uname);
        user.setPassword(Md5Util.md5(password));
        user.setNickname(uname);
        user.setRole("admin");
        user.setStatus(1);
        user.setAvatar(avatarUrl);
        user.setCreateTime(LocalDateTime.now());
        user.setUpdateTime(LocalDateTime.now());
        userMapper.insert(user);
        if (user.getId() == null) {
            throw new IllegalStateException("建号未返回主键");
        }

        BootstrapAccountVO vo = new BootstrapAccountVO();
        vo.setUserId(user.getId());
        vo.setUsername(uname);
        vo.setNickname(uname);
        vo.setRole("admin");
        vo.setAvatar(avatarUrl);
        return vo;
    }

    // ==================== 小工具 ====================

    private static int intOf(Integer value) {
        return value == null ? 0 : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }

    /** 会话态三元组（loggedIn / adminSession） */
    private static final class Session {

        private static final Session NONE = new Session(false, false);
        private static final Session USER = new Session(true, false);
        private static final Session ADMIN = new Session(true, true);

        private final boolean loggedIn;
        private final boolean admin;

        private Session(boolean loggedIn, boolean admin) {
            this.loggedIn = loggedIn;
            this.admin = admin;
        }
    }
}
