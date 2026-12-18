package com.example.agentdeepseek.ops.support;

import java.util.regex.Pattern;

/**
 * 初始管理员账号的用户名 / 密码规则（引导页 S3 建号与个人信息改用户名<b>共用同一套</b>）。
 *
 * <p>规则出自 01 产品设计 §4.1（前端同规则双保险）：
 * 用户名 3~32、仅 {@code a-z A-Z 0-9 _ -}、首字符字母或数字、不区分大小写唯一、存储保留大小写；
 * 密码 8~64、同时含字母与数字、不含空格、不等于用户名。</p>
 *
 * <p>返回值约定：{@code null} = 通过，非空 = 可直接展示给用户的错误文案。</p>
 */
public final class OnboardingCredentials {

    /** 用户名：首字符字母/数字，其余字母数字下划线连字符，总长 3~32（{2,31} + 首字符） */
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{2,31}$");

    private static final int USERNAME_MIN = 3;
    private static final int USERNAME_MAX = 32;
    private static final int PASSWORD_MIN = 8;
    private static final int PASSWORD_MAX = 64;

    private OnboardingCredentials() {
    }

    /**
     * 校验用户名格式。
     *
     * @param raw 原始输入（内部会 trim）
     * @return 错误文案；通过返回 {@code null}
     */
    public static String validateUsername(String raw) {
        if (raw == null) {
            return "用户名不能为空";
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return "用户名不能为空";
        }
        if (value.length() < USERNAME_MIN || value.length() > USERNAME_MAX) {
            return "用户名长度需为 3~32 位";
        }
        if (!USERNAME_PATTERN.matcher(value).matches()) {
            return "用户名只能包含字母、数字、下划线和连字符，且首字符需为字母或数字";
        }
        return null;
    }

    /**
     * 校验密码强度。
     *
     * @param raw      明文密码
     * @param username 同一批提交的用户名（用于「不得与用户名相同」判断，可为 null）
     * @return 错误文案；通过返回 {@code null}
     */
    public static String validatePassword(String raw, String username) {
        if (raw == null || raw.isEmpty()) {
            return "密码不能为空";
        }
        if (raw.length() < PASSWORD_MIN || raw.length() > PASSWORD_MAX) {
            return "密码长度需为 8~64 位";
        }
        if (raw.chars().anyMatch(Character::isWhitespace)) {
            return "密码不能包含空格";
        }
        boolean hasLetter = raw.chars().anyMatch(Character::isLetter);
        boolean hasDigit = raw.chars().anyMatch(Character::isDigit);
        if (!hasLetter || !hasDigit) {
            return "密码需同时包含字母和数字";
        }
        if (username != null && raw.equals(username.trim())) {
            return "密码不能与用户名相同";
        }
        return null;
    }
}
