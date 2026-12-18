package com.example.agentdeepseek.ops.acp.protocol;

/**
 * ACP 方法名 / 选项 id / sessionUpdate 取值的<b>唯一登记处</b>（Q-1：待联网校对，只改这里）。
 *
 * <p>硬约束：业务代码（{@code ops/acp/server/**} 等）不得出现任何方法名字面量，
 * 一律引用本类常量 —— 规范字面量演进时只需要改一个文件。</p>
 */
public final class AcpMethods {

    // ==================== 我方接收（方向 A：CodeCraft 作为 agent） ====================

    public static final String INITIALIZE = "initialize";
    public static final String AUTHENTICATE = "authenticate";
    public static final String SESSION_NEW = "session/new";
    public static final String SESSION_PROMPT = "session/prompt";
    public static final String SESSION_CANCEL = "session/cancel";
    public static final String SESSION_LOAD = "session/load";
    public static final String SESSION_SET_MODE = "session/set_mode";

    // ---- 官方 v1 另有、我方【未实现】（Q-1 校对后只登记，便于对照；要做得走设计变更）----
    public static final String SESSION_LIST = "session/list";
    public static final String SESSION_RESUME = "session/resume";
    public static final String SESSION_CLOSE = "session/close";
    public static final String SESSION_FORK = "session/fork";

    // ==================== 我方发出（方向 A） ====================

    public static final String SESSION_UPDATE = "session/update";
    public static final String SESSION_REQUEST_PERMISSION = "session/request_permission";

    /**
     * 权限请求只提供的两个选项（A-02 方案①）：<b>不存在 allow_always</b>。
     * 原因：会话级放行会让工具执行管道阶段 0 跳过改数据 / 越界 / 高危三层检查，直接拆掉「越界必确认」。
     */
    public static final String OPTION_ALLOW_ONCE = "allow_once";
    public static final String OPTION_REJECT_ONCE = "reject_once";

    /**
     * 官方 {@code PermissionOptionKind} 还有 allow_always / reject_always —— **本产品刻意不下发**
     * （方向 A 只给 allow_once / reject_once，C-3；方向 B 的写文件与 terminal 也不给 always，ARCH-5）。
     * 这里**只登记作对照，禁止**在任何 options 数组里出现。
     */
    public static final String OPTION_ALLOW_ALWAYS = "allow_always";
    public static final String OPTION_REJECT_ALWAYS = "reject_always";

    // ==================== 方向 B：我方作为 client 向外部 agent 提供的能力（2026-12-17 二期） ====================

    /** 外部 agent 发来的反向请求：读文件（工作目录内且非受保护目录 → 两档均自动通过 + 留痕） */
    public static final String FS_READ_TEXT_FILE = "fs/read_text_file";
    /** 外部 agent 发来的反向请求：写文件（**一律人工确认**，无「始终允许」） */
    public static final String FS_WRITE_TEXT_FILE = "fs/write_text_file";
    /** 终端类反向请求（**每次人工确认**，弹窗展示完整命令行 + 工作目录） */
    public static final String TERMINAL_CREATE = "terminal/create";
    public static final String TERMINAL_OUTPUT = "terminal/output";
    public static final String TERMINAL_WAIT_FOR_EXIT = "terminal/wait_for_exit";
    public static final String TERMINAL_KILL = "terminal/kill";
    public static final String TERMINAL_RELEASE = "terminal/release";

    // ==================== session/update 的 sessionUpdate 取值 ====================

    public static final String UPDATE_AGENT_MESSAGE_CHUNK = "agent_message_chunk";
    public static final String UPDATE_AGENT_THOUGHT_CHUNK = "agent_thought_chunk";
    public static final String UPDATE_TOOL_CALL = "tool_call";
    public static final String UPDATE_TOOL_CALL_UPDATE = "tool_call_update";
    public static final String UPDATE_PLAN = "plan";
    // ---- 官方 v1 另有（我方收到也不展示，直接忽略；Q-1 校对后登记）----
    public static final String UPDATE_USER_MESSAGE_CHUNK = "user_message_chunk";
    public static final String UPDATE_AVAILABLE_COMMANDS = "available_commands_update";
    public static final String UPDATE_CURRENT_MODE = "current_mode_update";

    // ==================== toolCall.status / stopReason ====================

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_IN_PROGRESS = "in_progress";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";

    public static final String STOP_END_TURN = "end_turn";
    public static final String STOP_CANCELLED = "cancelled";
    public static final String STOP_MAX_TOKENS = "max_tokens";
    public static final String STOP_REFUSAL = "refusal";
    /** 官方 v1 的 StopReason 还有这一档（达到本轮请求上限）；我方仅登记，按普通终态处理 */
    public static final String STOP_MAX_TURN_REQUESTS = "max_turn_requests";

    // ==================== JSON-RPC 成员名 ====================

    public static final String JSONRPC_VERSION = "2.0";
    public static final String FIELD_JSONRPC = "jsonrpc";
    public static final String FIELD_ID = "id";
    public static final String FIELD_METHOD = "method";
    public static final String FIELD_PARAMS = "params";
    public static final String FIELD_RESULT = "result";
    public static final String FIELD_ERROR = "error";

    private AcpMethods() {
    }
}
