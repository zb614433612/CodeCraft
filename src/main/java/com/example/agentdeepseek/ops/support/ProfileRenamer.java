package com.example.agentdeepseek.ops.support;

import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;

/**
 * 个人信息改用户名的校验与唯一性判定（从 {@code UserServiceImpl.updateProfile} 抽出，
 * 把主类控制在 400 行红线内，并让规则与引导页 S3 建号共用一套）。
 *
 * <p><b>契约（P-03 定死）</b>：payload 里的 {@code username} = 用户本次想设的新用户名；
 * <b>字段缺席 / 空白 / 与库中一致 → 不改名</b>。前端只在用户编辑过用户名时才带该字段。</p>
 *
 * <p><b>唯一性</b>：H2 连接串未开 {@code IGNORECASE}，{@code sys_user.username UNIQUE} 只挡精确同名
 * （{@code schema.sql:46}），因此大小写不敏感的唯一性必须靠应用层 {@code LOWER()} 查询。</p>
 */
public final class ProfileRenamer {

    private ProfileRenamer() {
    }

    /**
     * 判定本次是否需要改名（只判，不写库）。
     *
     * @param existing   库中现有用户
     * @param input      请求体（可为 null）
     * @param userMapper 用户数据访问（用于大小写不敏感查重）
     * @return 需要改成的用户名（已 trim）；{@code null} = 不改名
     * @throws BizException 40001 格式不合规则 / 40902 用户名已被占用
     */
    public static String prepareRename(User existing, User input, UserMapper userMapper) {
        if (existing == null || input == null || input.getUsername() == null) {
            return null;
        }
        String newUsername = input.getUsername().trim();
        if (newUsername.isEmpty() || newUsername.equals(existing.getUsername())) {
            return null;
        }
        String error = OnboardingCredentials.validateUsername(newUsername);
        if (error != null) {
            throw new BizException(40001, error);
        }
        if (userMapper.countByUsernameIgnoreCase(newUsername, existing.getId()) > 0) {
            throw new BizException(40902, "该用户名已被占用");
        }
        return newUsername;
    }
}
