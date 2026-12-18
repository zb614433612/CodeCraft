package com.example.agentdeepseek.ops.service.impl;

import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.model.vo.AccountStatsVO;
import com.example.agentdeepseek.ops.model.vo.BootstrapAccountVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingCompleteVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.service.ConfigService;
import com.example.agentdeepseek.ops.service.OnboardingService;
import com.example.agentdeepseek.ops.support.AvatarStore;
import com.example.agentdeepseek.ops.support.BizException;
import com.example.agentdeepseek.ops.support.OnboardingCredentials;
import com.example.agentdeepseek.ops.support.OnboardingSteps;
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
 * 引导状态服务实现（判定 / ST-4 推断 / 建号 / 完成落盘）。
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

    private static final String STATUS_COMPLETED = "completed";
    private static final String STATUS_NOT_COMPLETED = "notCompleted";
    private static final String TEMPLATE_OLLAMA = "ollama";
    private static final String MASKED_KEY = "****";

    private final UserMapper userMapper;
    private final ConfigService configService;
    private final ProviderConfigService providerConfigService;
    private final AvatarStore avatarStore;
    private final TokenAuthenticator tokenAuthenticator;
    private final TransactionTemplate txTemplate;

    /** 状态「读-判-写」的串行锁（ST-4 推断与 complete 共用） */
    private final ReentrantLock statusLock = new ReentrantLock();

    /** 建号互斥锁（包在事务外层） */
    private final ReentrantLock bootstrapLock = new ReentrantLock();

    public OnboardingServiceImpl(UserMapper userMapper,
                                 ConfigService configService,
                                 ProviderConfigService providerConfigService,
                                 AvatarStore avatarStore,
                                 TokenAuthenticator tokenAuthenticator,
                                 PlatformTransactionManager transactionManager) {
        this.userMapper = userMapper;
        this.configService = configService;
        this.providerConfigService = providerConfigService;
        this.avatarStore = avatarStore;
        this.tokenAuthenticator = tokenAuthenticator;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    // ==================== 聚合状态 ====================

    @Override
    public OnboardingStatusVO getStatus(String token) {
        AccountStatsVO stats = userMapper.selectAccountStats();
        boolean accountReady = intOf(stats == null ? null : stats.getReadyAdmins()) > 0;
        boolean modelReady = computeModelReady();
        String status = resolveStatus(accountReady, modelReady);
        Session session = resolveSession(token);

        List<String> steps = OnboardingSteps.plan(accountReady, modelReady, session.admin);

        OnboardingStatusVO vo = new OnboardingStatusVO();
        vo.setNeedOnboarding(!STATUS_COMPLETED.equalsIgnoreCase(status) || !accountReady);
        vo.setSteps(steps);
        vo.setFirstStep(OnboardingSteps.firstStep(steps));
        vo.setAccountReady(accountReady);
        vo.setAccountUnavailableReason(resolveUnavailableReason(stats, accountReady));
        vo.setModelReady(modelReady);
        vo.setOnboardingStatus(STATUS_COMPLETED.equalsIgnoreCase(status) ? "COMPLETED" : "NOT_COMPLETED");
        vo.setLoggedIn(session.loggedIn);
        vo.setAdminSession(session.admin);
        vo.setSessionSteps(OnboardingService.SESSION_STEPS);
        return vo;
    }

    /**
     * 三态判定 + ST-4 一次性推断（写一次即固定）。
     *
     * <p>两个键<b>分开关</b> try/catch：{@code onboarding.completed-at} 写失败不得影响
     * {@code onboarding.status} 落盘；status 写失败也不得让 status 接口 500（只记 warn）。</p>
     */
    private String resolveStatus(boolean accountReady, boolean modelReady) {
        statusLock.lock();
        try {
            String raw = configService.getValue(KEY_STATUS);
            if (raw != null && !raw.isBlank()) {
                String v = raw.trim();
                if (STATUS_COMPLETED.equalsIgnoreCase(v)) {
                    return STATUS_COMPLETED;
                }
                if (STATUS_NOT_COMPLETED.equalsIgnoreCase(v)) {
                    return STATUS_NOT_COMPLETED;
                }
                log.warn("[onboarding] sys_config['{}'] 值无法识别: {}，按未写入处理并覆盖", KEY_STATUS, raw);
            }
            // 未写入（老库 / 全新库 / 重置后）→ 一次性推断
            boolean completed = accountReady && modelReady;
            String inferred = completed ? STATUS_COMPLETED : STATUS_NOT_COMPLETED;
            try {
                configService.setValue(KEY_STATUS, inferred);
            } catch (Exception e) {
                log.warn("[onboarding] 引导状态推断写库失败（不影响本次判定）: {}", e.getMessage());
            }
            if (completed) {
                try {
                    configService.setValue(KEY_COMPLETED_AT, LocalDateTime.now().toString());
                } catch (Exception e) {
                    log.warn("[onboarding] completed-at 写入失败（不影响 status 落盘）: {}", e.getMessage());
                }
            }
            return inferred;
        } finally {
            statusLock.unlock();
        }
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

    // ==================== 引导完成落盘 ====================

    @Override
    public OnboardingCompleteVO complete(Long userId) {
        User user = (userId == null) ? null : userMapper.selectById(userId).orElse(null);
        if (user == null || user.getStatus() == null || user.getStatus() != 1 || !"admin".equals(user.getRole())) {
            throw new BizException(40301, "管理员会话已失效，请重新登录");
        }
        statusLock.lock();
        try {
            configService.setValue(KEY_STATUS, STATUS_COMPLETED);
        } finally {
            statusLock.unlock();
        }
        String at = LocalDateTime.now().toString();
        try {
            configService.setValue(KEY_COMPLETED_AT, at);
        } catch (Exception e) {
            log.warn("[onboarding] completed-at 写入失败（不影响完成态）: {}", e.getMessage());
        }
        OnboardingCompleteVO vo = new OnboardingCompleteVO();
        vo.setOnboardingStatus("COMPLETED");
        vo.setCompletedAt(at);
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
