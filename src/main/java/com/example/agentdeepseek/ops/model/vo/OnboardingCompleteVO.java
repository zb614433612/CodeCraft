package com.example.agentdeepseek.ops.model.vo;

import lombok.Data;

/**
 * 引导完成落盘响应（{@code POST /api/onboarding/complete} 的 {@code data}）。
 */
@Data
public class OnboardingCompleteVO {

    /** 恒为 COMPLETED（落盘失败会走异常分支，不会返回本对象） */
    private String onboardingStatus;

    /** 完成时间（ISO 字符串，写入 sys_config['onboarding.completed-at']，审计用） */
    private String completedAt;
}
