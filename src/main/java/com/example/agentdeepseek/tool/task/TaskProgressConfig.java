package com.example.agentdeepseek.tool.task;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 搭车式任务进度更新配置（{@code codecraft.task-progress.*}）。
 *
 * <p>配置项与 {@code application.yml} 的键一一对应，不要只写 yml 不写字段——
 * 对不上的键会被框架静默忽略，形成「看起来配了、实际没生效」的死配置。</p>
 *
 * <p><b>为什么用 {@code @Component} 而不是 {@code @Configuration}</b>：
 * 配置类被 CGLIB 代理后，属性绑定作用在代理对象上，历史上出现过
 * 「字段一直保持默认值、yml 明明写了」的静默失效。属性持有者用普通组件注册最稳。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "codecraft.task-progress")
public class TaskProgressConfig {

    /** 总开关：false 时完全关闭（工具定义里不再下发字段，执行时也不提取） */
    private boolean enabled = true;

    /** 单次进度清单的最大行数，超出按顺序截断 */
    private int maxLines = 20;

    /** 单行最大字符数，超出截断 */
    private int maxLineLength = 120;
}
