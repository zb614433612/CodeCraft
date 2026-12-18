package com.example.agentdeepseek.ops.model.vo;

import lombok.Data;

import java.util.List;

/**
 * 引导聚合状态（{@code GET /api/onboarding/status} 的 {@code data}）。
 *
 * <p><b>不含敏感数据</b>：没有 username / password / apiKey / baseUrl，{@code modelReady} 只回布尔。
 * 所有判定由后端算完下发，前端不自行拼装（F5-1）。</p>
 *
 * <p>{@code onboardingStatus} 对外只有两态（{@code NOT_COMPLETED / COMPLETED}）：
 * 「未写入」只存在于库层（键不存在），{@code resolveStatus} 一律先写库再返回两态之一。</p>
 */
@Data
public class OnboardingStatusVO {

    /** ST-1：(onboardingStatus != completed) || !accountReady */
    private boolean needOnboarding;

    /** 步骤集合快照（"S1".."S6"、"S4a"），按显示顺序 */
    private List<String> steps;

    /** 本次落点 = steps[0]（ST-3）；空列表时 null */
    private String firstStep;

    /** 是否存在可用管理员（role=admin && status=1 && 密码非空） */
    private boolean accountReady;

    /** accountReady=false 时的成因，四值 + NONE（accountReady=true 时恒为 NONE） */
    private String accountUnavailableReason;

    /** 是否已配置可用 Provider（只看 Provider 自身 key，不看 sys_config 兜底） */
    private boolean modelReady;

    /** 引导状态：NOT_COMPLETED / COMPLETED（对外两态） */
    private String onboardingStatus;

    /** 当前请求带的 token 是否有效（DB 复核 status=1） */
    private boolean loggedIn;

    /** loggedIn && role=admin && status=1 */
    private boolean adminSession;

    /** 需要会话的步骤权威清单（本期恒 ["S4","S5","S6"]），前端不得硬编码 */
    private List<String> sessionSteps;
}
