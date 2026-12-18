package com.example.agentdeepseek.ops.support;

import com.example.agentdeepseek.ops.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

/**
 * 用户数据初始化（启动时只做建表探活）。
 *
 * <p>归属 ops 域：启动初始化只依赖 ops 域门面（UserService），不直连数据访问层；
 * 与 ops 域其它启动组件（McpClientManager 等）同构。建表动作由
 * {@code userService.ensureTable()} 转发。</p>
 *
 * <p><b>2026-12-17：不再创建默认管理员（admin/123456）</b>——初始管理员账号由引导页创建
 * （{@code POST /api/onboarding/bootstrap-account}）。启动期不预置任何账号/密码。</p>
 */
@Component
@Slf4j
public class UserInitializer implements CommandLineRunner {

    private final UserService userService;

    public UserInitializer(UserService userService) {
        this.userService = userService;
    }

    @Override
    public void run(String... args) {
        try {
            // 创建用户表（如果不存在）
            userService.ensureTable();
            log.info("用户表初始化完成（初始账号由引导页创建）");
        } catch (Exception e) {
            log.error("用户初始化失败", e);
        }
    }
}
