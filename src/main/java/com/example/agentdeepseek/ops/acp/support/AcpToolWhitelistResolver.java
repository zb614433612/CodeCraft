package com.example.agentdeepseek.ops.acp.support;

import java.util.ArrayList;
import java.util.List;

/**
 * 方向 A 工具白名单三态解析（FA2）。
 *
 * <ul>
 *   <li>{@link #MODE_READONLY_SET}：只读集（{@code readOnly=true} 的工具），默认档；</li>
 *   <li>{@link #MODE_SPECIFIED}：用户勾选的工具（必须非空，否则保存被拒）；</li>
 *   <li>{@link #MODE_ALL}：全部已注册工具（保存需二次确认 {@code riskAcknowledged}）。</li>
 * </ul>
 *
 * <p>纯函数，无状态；调用方负责把结果写进内置 ACP 智能体的 {@code tool_names}。</p>
 */
public final class AcpToolWhitelistResolver {

    public static final String MODE_READONLY_SET = "READONLY_SET";
    public static final String MODE_SPECIFIED = "SPECIFIED";
    public static final String MODE_ALL = "ALL";

    public static final List<String> ALL_MODES = List.of(MODE_READONLY_SET, MODE_SPECIFIED, MODE_ALL);

    private AcpToolWhitelistResolver() {
    }

    /**
     * 解析白名单。
     *
     * @param mode      三态之一（未知值抛 {@link IllegalArgumentException}，不静默）
     * @param specified 用户勾选的工具名（{@code SPECIFIED} 时生效）
     * @param allTools  全部已注册工具名（含只读判定由调用方预处理，见 {@link #readOnlyNames}）
     * @param readOnly  只读工具名集合（{@code READONLY_SET} 时使用）
     * @return 白名单（有序、去重）；**保证非空**，为空说明配置非法（调用方应拒绝保存/启用）
     */
    public static List<String> resolve(String mode, List<String> specified,
                                       List<String> allTools, List<String> readOnly) {
        String m = normalize(mode);
        List<String> picked;
        if (MODE_ALL.equals(m)) {
            picked = allTools;
        } else if (MODE_SPECIFIED.equals(m)) {
            picked = specified == null ? List.of() : specified;
        } else {
            picked = readOnly == null ? List.of() : readOnly;
        }
        return distinct(picked);
    }

    /** 归一 + 校验（null/空 → 默认只读集；未知值抛异常） */
    public static String normalize(String mode) {
        if (mode == null || mode.isBlank()) {
            return MODE_READONLY_SET;
        }
        String m = mode.trim().toUpperCase();
        if (!ALL_MODES.contains(m)) {
            throw new IllegalArgumentException("未知的白名单模式：" + mode
                    + "（仅支持 READONLY_SET / SPECIFIED / ALL）");
        }
        return m;
    }

    /**
     * 校验工具名：返回未知（未注册）的工具名列表（空列表 = 全部合法）。
     * 调用方据此返回 400 并明确提示，不静默忽略（A-2 要求）。
     */
    public static List<String> unknownNames(List<String> names, List<String> allTools) {
        List<String> unknown = new ArrayList<>();
        if (names == null) {
            return unknown;
        }
        for (String n : names) {
            if (n == null || n.isBlank()) {
                continue;
            }
            if (allTools == null || !allTools.contains(n)) {
                unknown.add(n);
            }
        }
        return unknown;
    }

    private static List<String> distinct(List<String> src) {
        List<String> out = new ArrayList<>();
        if (src == null) {
            return out;
        }
        for (String s : src) {
            if (s != null && !s.isBlank() && !out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }
}
