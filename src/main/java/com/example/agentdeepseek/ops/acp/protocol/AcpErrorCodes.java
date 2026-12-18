package com.example.agentdeepseek.ops.acp.protocol;

/**
 * ACP 错误码与拒绝类文案的<b>唯一登记处</b>。
 *
 * <p><b>Q-1 已联网校对（2026-12-17）</b>：官方码取自 ACP v1 官方 SDK 的 {@code RequestError} 工厂
 * （{@code @agentclientprotocol/sdk/dist/core/jsonrpc.js}，随 {@code claude-agent-acp} 本地安装）与
 * 官方 schema（{@code schema/v1/schema.json}）。校对结果见 {@code 06-开发自测报告.md}「Q-1 官方 schema 校对结果」。</p>
 *
 * <p>硬规则（ARCH-6）：所有拒绝类结果都给<b>可读文本</b>，不给裸码。</p>
 *
 * <p><b>码段约定</b>：<br>
 * · JSON-RPC 标准码 {@code -32700/-32600/-32601/-32602/-32603}；<br>
 * · ACP 官方码 {@code -32800 / -32000 / -32002 / -32022}（本地只登记，按需使用）；<br>
 * · <b>产品自定义码一律用 {@code -32050..-32059}</b> —— 原先用的 {@code -32000}（入口未开启）与
 * {@code -32002}（会话数上限）<b>与官方语义撞车</b>（官方 -32000 = Authentication required，
 * -32002 = Resource not found / sessionNotFound），已在本轮改到下面的专用段。</p>
 */
public final class AcpErrorCodes {

    // ==================== JSON-RPC 标准码（官方一致） ====================

    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;

    // ==================== ACP 官方码（校对后登记；本地按需使用） ====================

    /** 官方 {@code RequestError.requestCancelled()}：请求被取消（ACP 规定 session/cancel 后回这个） */
    public static final int REQUEST_CANCELLED = -32800;
    /** 官方 {@code RequestError.authRequired()}：需要认证 */
    public static final int AUTH_REQUIRED = -32000;
    /** 官方 {@code RequestError.resourceNotFound()} / {@code sessionNotFound()}（带 data.sessionId） */
    public static final int RESOURCE_NOT_FOUND = -32002;
    /** 官方 {@code RequestError.unsupportedProtocolVersion()}：不支持的协议版本（data 里有 requested/supported） */
    public static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;

    // ==================== 产品自定义码（专用段 -32050..-32059，不占官方语义） ====================

    /** ACP 入口未开启（握手前就返回，客户端据此直接报错退出） */
    public static final int ENTRY_DISABLED = -32050;
    /** 会话忙：该会话一轮未结束 */
    public static final int SESSION_BUSY = -32051;
    /** 活跃会话数已达上限 */
    public static final int SESSION_LIMIT = -32052;
    /** 会话不存在 / 已关闭 */
    public static final int SESSION_NOT_FOUND = -32053;

    /**
     * 权限被拒。**只作为工具结果文本使用**，不作为 JSON-RPC 错误返回。
     */
    public static final int PERMISSION_DENIED = -32054;
    /** 工具未开放（不在白名单）。同样只作工具结果文本。 */
    public static final int TOOL_NOT_EXPOSED = -32055;

    // ==================== 可读文案 ====================

    public static final String TEXT_ENTRY_DISABLED =
            "ACP 入口未开启：请在 CodeCraft「ACP 管理」中打开「作为 ACP Agent 对外」";
    public static final String TEXT_SESSION_BUSY = "会话忙：该会话上一轮尚未结束，请先等待或取消";
    public static final String TEXT_SESSION_NOT_FOUND = "会话不存在或已关闭";
    public static final String TEXT_USER_REJECTED = "用户拒绝";
    public static final String TEXT_TOOL_NOT_EXPOSED = "该工具未开放";
    public static final String TEXT_VERSION_UNSUPPORTED = "协议版本不支持：本次支持的 protocolVersion 为 ";
    public static final String TEXT_BRIDGE_UNAVAILABLE =
            "无法连接 CodeCraft 桌面端（请先启动桌面端并在「ACP 管理」中开启对外提供）";

    private AcpErrorCodes() {
    }

    public static JsonRpcError err(int code, String message) {
        return JsonRpcError.of(code, message);
    }

    /** 「当前 ACP 会话数已达上限（N）」——文案里必须带数值（RA-7 / EX-10） */
    public static String sessionLimitText(int maxActiveSessions) {
        return "当前 ACP 会话数已达上限（" + maxActiveSessions + "）";
    }

    /** 版本不支持时的可读原因 */
    public static String versionUnsupportedText() {
        return TEXT_VERSION_UNSUPPORTED + AcpProtocolVersion.CURRENT;
    }
}
