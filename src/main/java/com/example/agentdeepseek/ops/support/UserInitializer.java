package com.example.agentdeepseek.ops.support;

import com.example.agentdeepseek.ops.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

/**
 * 用户数据初始化（首次启动建表 + 默认管理员）。
 *
 * <p>归属 ops 域：启动初始化只依赖 ops 域门面（UserService），不直连数据访问层；
 * 与 ops 域其它启动组件（McpClientManager 等）同构。建表动作由
 * {@code userService.ensureTable()} 转发。</p>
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
            log.info("用户表初始化完成");

            // 创建默认管理员用户（如果不存在）
            userService.createDefaultAdminIfNotExists();
            log.info("默认用户初始化完成");
        } catch (Exception e) {
            log.error("用户初始化失败", e);
        }
    }
}
