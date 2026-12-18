package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.ops.model.vo.BootstrapAccountVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 新手引导状态服务（ops 域）—— **只读**，不保存任何引导状态。
 *
 * <p>返工轮 v5（04 §16.2）：引导完成态落**本机安装标记**（Electron {@code onboarding-pending} /
 * 浏览器 {@code cc-onboarding-seen}），后端不再读写 {@code sys_config} 的
 * {@code onboarding.status} / {@code onboarding.completed-at}
 * （两个键<b>已废弃：不读不写</b>；旧库残留键无副作用，{@code reset-data} 会整表清空）。</p>
 */
public interface OnboardingService {

    /** 需要会话的步骤权威清单（恒 ["A2","O3"]；O4 落本机，不是会话步骤），前端不得硬编码 */
    List<String> SESSION_STEPS = List.of("A2", "O3");

    /**
     * 聚合引导状态（{@code GET /api/onboarding/status}）—— **纯读，无任何写副作用**。
     *
     * @param token 请求带的 Bearer token（可为 null / 无效：匿名端点）
     * @return 聚合状态（6 字段，不含任何敏感字段）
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
}
