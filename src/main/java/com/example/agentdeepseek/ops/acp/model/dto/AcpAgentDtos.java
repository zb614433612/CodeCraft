package com.example.agentdeepseek.ops.acp.model.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 方向 B（外部 ACP Agent 配置）的入参 / 出参载体。
 *
 * <p>敏感值口径：{@code env} 的 value **永不出现在任何出参里**（只给 hasEnv / envCount /
 * secretCount / envKeys（key + 是否敏感））；更新时 value 传 null / 空 = 保持原值。</p>
 */
public final class AcpAgentDtos {

    private AcpAgentDtos() {
    }

    /** 环境变量项（入参用：value 只在提交时带） */
    @Data
    public static class EnvVar {
        private String key;
        private String value;
        private boolean secret;
    }

    /** 环境变量的「键」视图（出参用：**没有 value**） */
    @Data
    public static class EnvKeyVO {
        private String key;
        private boolean secret;

        public EnvKeyVO() {
        }

        public EnvKeyVO(String key, boolean secret) {
            this.key = key;
            this.secret = secret;
        }
    }

    /** B-3 / B-4 入参 */
    @Data
    public static class SaveRequest {
        private String name;
        private String description;
        private String command;
        /** 参数按行录入（不做 shell 展开） */
        private List<String> args = new ArrayList<>();
        private List<EnvVar> env = new ArrayList<>();
        private String workDir;
        /** MANUAL / AUTO */
        private String permissionLevel;
        private Integer connectTimeoutSec;
        private Integer taskTimeoutSec;
        private Boolean enabled;
        private Boolean autoConnect;
        /** 保存「启动命令」时的一次性风险确认 */
        private Boolean riskAcknowledged;
    }

    /** B-1 / B-2 出参 */
    @Data
    public static class AgentVO {
        private Long id;
        private String name;
        private String description;
        /** 命令摘要（command + 前几个参数，最多 120 字符） */
        private String commandSummary;
        private String permissionLevel;
        private boolean enabled;
        private boolean autoConnect;
        /** 六态：DISABLED / IDLE / CONNECTING / CONNECTED / FAILED / DISCONNECTING */
        private String state;
        /** 失败分类（6 类枚举之一，state=FAILED 时有值） */
        private String failureKind;
        private String failureReason;
        private int connectTimeoutSec;
        private int taskTimeoutSec;
        private boolean hasEnv;
        private int envCount;
        private int secretCount;
        private boolean busy;
        private String runningCallId;
        private String workDir;
        /** 仅 B-2（详情）回填：参数按行 + 环境变量 key（无 value） */
        private List<String> argsLines;
        private List<EnvKeyVO> envKeys;
    }

    /** B-8 试连接结果 */
    @Data
    public static class TestResultVO {
        private boolean ok;
        private String failureKind;
        private String message;
        private long elapsedMs;
    }

    /** B-9 可委托列表项 */
    @Data
    public static class DelegatableVO {
        private Long id;
        private String name;
        private String state;
        private boolean busy;
        /** 不可选时的原因（未连接 / 已停用 / 正在连接…） */
        private String reason;
        private boolean selectable;
    }
}
