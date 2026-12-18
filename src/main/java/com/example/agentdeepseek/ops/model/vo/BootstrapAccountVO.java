package com.example.agentdeepseek.ops.model.vo;

import lombok.Data;

/**
 * 引导期建号响应（{@code POST /api/onboarding/bootstrap-account} 的 {@code data}）。
 *
 * <p><b>不含 token、不含 password</b>：建号成功由前端立即用用户刚输入的
 * 用户名 + 密码走现有两步登录链路（{@code /api/user/random-code} → {@code /api/user/login}）
 * 建立管理员会话，token 仍只有 {@code UserServiceImpl.login} 一处产生。</p>
 */
@Data
public class BootstrapAccountVO {

    private Long userId;

    private String username;

    private String nickname;

    private String role;

    /** 头像 URL（未上传则为 null，前端按昵称首字兜底） */
    private String avatar;
}
