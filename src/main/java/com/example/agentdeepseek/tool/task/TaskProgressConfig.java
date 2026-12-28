package com.example.agentdeepseek.tool.task;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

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

    /**
     * 任务清单提醒（提示型检测）的阈值与名单。
     *
     * <p><b>必须初始化</b>：yml 里没配 {@code guard} 时若为 null，读取阈值就会 NPE。</p>
     */
    private Guard guard = new Guard();

    /**
     * 提醒阈值与推进型工具名单。
     *
     * <p>这里<b>只有业务阈值</b>：没有 {@code mode}（warn/enforce）、没有提醒总开关、
     * 没有任何拦截位——停用路径是把阈值调大或把名单置空（{@code push-tools: []}）。</p>
     */
    @Data
    public static class Guard {

        /** 无未完成清单时，每多少次推进型调用提醒一次（K） */
        private int kThreshold = 3;

        /** 有未完成清单时，每多少次推进型调用提醒一次（M） */
        private int mThreshold = 6;

        /** 静默超过该分钟数则计数归零；<= 0 时按默认 10 分钟处理 */
        private int idleResetMinutes = 10;

        /**
         * 推进型工具名单（显式配置，<b>不得</b>从权限元数据派生——
         * 权限元数据讲的是「要不要授权」，与「是否推进任务」不是一回事）。
         */
        private List<String> pushTools = new ArrayList<>(List.of(
                "file_writer", "command", "git", "desktop", "browser", "agent", "agent_invoke", "schedule_task"));
    }
}
