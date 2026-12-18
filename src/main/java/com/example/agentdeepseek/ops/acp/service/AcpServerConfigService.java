package com.example.agentdeepseek.ops.acp.service;

import com.example.agentdeepseek.ops.acp.model.dto.AcpServerConfigUpdateRequest;
import com.example.agentdeepseek.ops.acp.model.vo.AcpServerConfigVO;
import com.example.agentdeepseek.ops.acp.model.vo.AcpToolVO;

import java.util.List;

/**
 * 方向 A（CodeCraft 作为 ACP Agent）配置服务。
 *
 * <p>配置真源 = {@code sys_config} 的 {@code acp.*} 键（运行时配置，页面可改，即时生效）；
 * 工具白名单的实际执行点 = 一条内置 {@code agent_config} 记录的 {@code tool_names}。</p>
 */
public interface AcpServerConfigService {

    /** 内置 ACP 智能体在 {@code agent_config} 里的固定名称（可见性过滤按 id，名称仅作兜底识别） */
    String ACP_AGENT_NAME = "ACP 会话（内置）";

    /**
     * 内置 ACP 智能体 id 的 sys_config 键（唯一写法）。
     *
     * <p>{@code agent} 域做可见性排除时要读同一个键 —— 跨域只允许引 {@code service/} 接口，
     * 所以常量定义在本接口（而不在实现类）。</p>
     */
    String KEY_AGENT_CONFIG_ID = "acp.server.agent-config-id";

    /** sys_config 键：ACPServer 运行时开关（浏览器/ACP 页读写） */
    String KEY_ENABLED = "acp.server.enabled";

    /** A-1：读配置（activeSessionCount 由 controller 补齐） */
    AcpServerConfigVO getConfig();

    /** A-2：保存配置（校验失败抛 {@link IllegalArgumentException}，由 controller 转 400） */
    AcpServerConfigVO updateConfig(AcpServerConfigUpdateRequest request);

    /** A-3：可选工具清单（ToolRegistry + ToolPermissionRegistry 元数据） */
    List<AcpToolVO> listTools();

    /** 当前白名单解析结果（工具名列表） */
    List<String> resolveWhitelist();

    /** 方向 A 权限档位（manual / readonly） */
    String getPermissionMode();

    /** 运行时总开关 */
    boolean isEnabled();

    /** 内置 ACP 智能体 id；不存在则创建，id 写进 sys_config（幂等） */
    Long getOrCreateBuiltinAgentConfigId();

    /** 只读获取（未创建时返回 null） */
    Long getBuiltinAgentConfigId();

    /** 把当前白名单同步到内置智能体的 tool_names（白名单/开关变更后调用） */
    void syncBuiltinAgentTools();

    /** 供外部编辑器复制的启动命令；取不到 jar 路径时返回 null */
    String launchCommand();
}
