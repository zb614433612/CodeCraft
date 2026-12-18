package com.example.agentdeepseek.ops.model.vo;

import lombok.Data;

import java.util.List;

/**
 * 引导聚合状态（{@code GET /api/onboarding/status} 的 {@code data}）—— **6 字段**（返工轮 v5 · 04 §16.2.1）。
 *
 * <p><b>不含敏感数据</b>：没有 username / password / apiKey / baseUrl，{@code modelReady} 只回布尔。</p>
 *
 * <p><b>已删除的字段</b>：{@code needOnboarding}（「进不进引导页」改由前端按<b>本机安装标记</b>判定）、
 * {@code onboardingStatus}（引导状态不再存后端）、{@code steps} / {@code firstStep}
 * （步骤快照与落点改由前端纯函数 {@code buildSteps / computeLandingStep} 算）。</p>
 */
@Data
public class OnboardingStatusVO {

    /** 是否存在可用管理员（role=admin && status=1 && 密码非空） */
    private boolean accountReady;

    /** accountReady=false 时的成因，四值 + NONE（accountReady=true 时恒为 NONE） */
    private String accountUnavailableReason;

    /** 是否已配置可用 Provider（只看 Provider 自身 key，不看 sys_config 兜底） */
    private boolean modelReady;

    /** 当前请求带的 token 是否有效（DB 复核 status=1）—— 诊断用，不参与引导判定 */
    private boolean loggedIn;

    /** loggedIn && role=admin && status=1 */
    private boolean adminSession;

    /** 需要会话的步骤权威清单（恒 ["A2","O3"]），前端不得硬编码（O4 落本机，不是会话步骤） */
    private List<String> sessionSteps;
}
