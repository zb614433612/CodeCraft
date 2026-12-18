package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.ops.model.vo.BootstrapAccountVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingCompleteVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.support.OnboardingSteps;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 新手引导状态服务（ops 域）。
 *
 * <p>引导完成态唯一权威来源 = {@code sys_config} 的两个键：</p>
 * <ul>
 *   <li>{@code onboarding.status}：<b>键不存在（或空串）= 未写入</b> / {@code notCompleted} / {@code completed}</li>
 *   <li>{@code onboarding.completed-at}：完成时间（ISO 字符串，审计用）</li>
 * </ul>
 *
 * <p>三态硬约束（01 §5.1 IMP-4）：</p>
 * <ol>
 *   <li>{@code schema.sql} <b>禁止</b>给这两个键加 INSERT 初始行（会把「未写入」坍缩成 notCompleted）；</li>
 *   <li>判断必须三态显式分支（未写入 → 推断 / notCompleted → 原样 / completed → 原样）。</li>
 * </ol>
 */
public interface OnboardingService {

    /** sys_config 键：引导状态（notCompleted / completed） */
    String KEY_STATUS = "onboarding.status";

    /** sys_config 键：引导完成时间（ISO 字符串，仅置 completed 时写） */
    String KEY_COMPLETED_AT = "onboarding.completed-at";

    /** 需要会话的步骤权威清单（与 {@link OnboardingSteps#SESSION_STEPS} 同源，前端不得硬编码） */
    List<String> SESSION_STEPS = OnboardingSteps.SESSION_STEPS;

    /**
     * 聚合引导状态（{@code GET /api/onboarding/status}）。
     *
     * <p><b>副作用</b>：首次调用（键不存在）会幂等写一次 {@code sys_config}（ST-4 老库一次性推断），
     * 写失败只记 warn，不影响本次判定。此后该键已存在 → 不再自动改写。</p>
     *
     * @param token 请求带的 Bearer token（可为 null / 无效：匿名端点）
     * @return 聚合状态（不含任何敏感字段）
     */
    OnboardingStatusVO getStatus(String token);

    /**
     * 引导期建号（{@code POST /api/onboarding/bootstrap-account}，匿名）。
     *
     * @param username 用户名（明文，保留大小写）
     * @param password 明文密码（后端 MD5 存库，沿用 {@code UserServiceImpl.createUser} 口径）
     * @param avatar   头像文件（可不传）
     * @return 新建的管理员（<b>不含 token / password</b>）
     */
    BootstrapAccountVO bootstrapAccount(String username, String password, MultipartFile avatar);

    /**
     * 引导完成落盘（{@code POST /api/onboarding/complete}，需管理员会话）。
     *
     * @param userId 当前登录用户 id（来自过滤器注入的 request attribute）
     * @return 完成态与完成时间；重复调用幂等成功
     */
    OnboardingCompleteVO complete(Long userId);
}
