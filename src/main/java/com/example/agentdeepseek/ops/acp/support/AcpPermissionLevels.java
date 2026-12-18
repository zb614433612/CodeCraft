package com.example.agentdeepseek.ops.acp.support;

import java.util.List;

/**
 * 方向 A 权限档位 → {@code ChatRequest.permissionLevel} 的<b>唯一映射</b>（D-01 / R-1）。
 *
 * <p>为什么要有这个类：{@code permissionLevel} 是字符串字段，取值若与既有判定口径不一致
 * （大小写、别名），<b>不会有任何编译期报错</b>，症状是「页面选了只读档，工具照跑不拒」——
 * 安全档静默失效。所以：</p>
 * <ol>
 *   <li>档位字面量只在本类出现，未知/拼错的值 <b>直接抛异常</b>（不静默降级为「不设限」）；</li>
 *   <li>映射目标字面量只以 {@link #CHAT_PERMISSION_LEVEL_READ} 一处出现，并与既有
 *       {@code ToolExecutionPipeline} 阶段 1.0 的判定（{@code "read".equals(taskPermissionLevel)}）
 *       一一对应 —— 一致性由 {@code AcpBridgeControllerTest} 的断言守住。</li>
 * </ol>
 *
 * <p>档位收窄（04 §5.4，评审 Q-2 已裁定）：方向 A 只有 {@code manual}（默认）/ {@code readonly}，
 * <b>没有 auto</b>。</p>
 */
public final class AcpPermissionLevels {

    /** 手动档（默认）：改数据 / 越界路径逐次确认 */
    public static final String MODE_MANUAL = "manual";
    /** 只读档：只读工具可用，会改数据或高危的工具一律拒绝（阶段 1.0） */
    public static final String MODE_READONLY = "readonly";

    /**
     * {@code ChatRequest.permissionLevel} 的只读档字面量。
     * 对应 {@code ToolExecutionPipeline} 阶段 1.0：{@code "read".equals(taskPermissionLevel)} → 拒绝
     * affectsData / highRisk 的工具。
     */
    public static final String CHAT_PERMISSION_LEVEL_READ = "read";

    /** 手工档不设权限档位（null）：只靠 executionMode=manual 的阶段 1.1 / 1.2 */
    public static final String CHAT_PERMISSION_LEVEL_NONE = null;

    private static final List<String> ALL_MODES = List.of(MODE_MANUAL, MODE_READONLY);

    private AcpPermissionLevels() {
    }

    /** 全部合法档位（供 A-1 出参 / 校验） */
    public static List<String> allModes() {
        return ALL_MODES;
    }

    /**
     * 归一 + 校验。null / 空 → {@code manual}（默认档）；未知值 → 抛 {@link IllegalArgumentException}。
     */
    public static String normalize(String mode) {
        if (mode == null || mode.isBlank()) {
            return MODE_MANUAL;
        }
        String m = mode.trim().toLowerCase();
        if (!ALL_MODES.contains(m)) {
            throw new IllegalArgumentException("未知的 ACP 权限档位：" + mode
                    + "（仅支持 manual / readonly）");
        }
        return m;
    }

    /**
     * 档位 → {@code ChatRequest.permissionLevel}（唯一映射）。
     *
     * @param mode {@code manual} / {@code readonly}
     * @return {@code readonly} → {@code "read"}；{@code manual} → {@code null}（不设权限档位）
     * @throws IllegalArgumentException 未知档位（不静默按 manual 处理）
     */
    public static String toChatPermissionLevel(String mode) {
        String m = normalize(mode);
        if (MODE_READONLY.equals(m)) {
            return CHAT_PERMISSION_LEVEL_READ;
        }
        return CHAT_PERMISSION_LEVEL_NONE;
    }

    /** 工具执行模式：方向 A 固定在 manual（阶段 1.1 / 1.2 的生效前提，04 A-04 写死） */
    public static String executionMode() {
        return "manual";
    }
}
