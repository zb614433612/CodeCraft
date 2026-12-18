package com.example.agentdeepseek.ops.model.vo;

import lombok.Data;

/**
 * 账号快照四计数（{@code accountReady} 与 {@code accountUnavailableReason} 一次查询算完）。
 *
 * <p>字段用包装类型：{@code SUM(...)} 在空表上返回 {@code NULL}，调用方需按 0 兜底。</p>
 */
@Data
public class AccountStatsVO {

    /** role=admin && status=1 && password 非空 → accountReady 的判据 */
    private Integer readyAdmins;

    /** role=admin && status=0 → ADMIN_DISABLED */
    private Integer disabledAdmins;

    /** role=admin && (password is null 或空串) → ADMIN_PASSWORD_EMPTY */
    private Integer passwordEmptyAdmins;

    /** sys_user 总行数 → 无 admin 角色时为 NO_ADMIN_ROLE，0 行时为 NO_ACCOUNT */
    private Integer totalUsers;
}
