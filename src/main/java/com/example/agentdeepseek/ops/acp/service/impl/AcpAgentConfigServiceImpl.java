package com.example.agentdeepseek.ops.acp.service.impl;

import com.example.agentdeepseek.ops.acp.client.AcpConnectionState;
import com.example.agentdeepseek.ops.acp.client.AcpLinkState;
import com.example.agentdeepseek.ops.acp.mapper.AcpAgentConfigMapper;
import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.AcpAgentConfigService;
import com.example.agentdeepseek.ops.acp.support.AcpAgentConfigCodec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 外部 ACP Agent 配置实现（方向 B）。
 *
 * <p>敏感值口径（AC-X1）：`env` 的 **value 永不出现在任何 VO / 日志**（只给 hasEnv / envCount /
 * secretCount / envKeys（key + secret 标记））；更新时 value 为空 = 保持原值。</p>
 */
@Slf4j
@Service
public class AcpAgentConfigServiceImpl implements AcpAgentConfigService {

    private static final int DEFAULT_CONNECT_TIMEOUT = 30;
    private static final int DEFAULT_TASK_TIMEOUT = 600;
    private static final String DEFAULT_PERMISSION = "MANUAL";

    private final AcpAgentConfigMapper mapper;
    /** 实时态来源（连接管理器）；用 ObjectProvider 容忍「尚未装配」（单测 / 启动早期） */
    private final ObjectProvider<AcpLinkState> linkStates;

    public AcpAgentConfigServiceImpl(AcpAgentConfigMapper mapper, ObjectProvider<AcpLinkState> linkStates) {
        this.mapper = mapper;
        this.linkStates = linkStates;
    }

    // ==================== 读 ====================

    @Override
    public List<AcpAgentDtos.AgentVO> listAll() {
        List<AcpAgentDtos.AgentVO> out = new ArrayList<>();
        for (AcpAgentConfig cfg : mapper.selectAll()) {
            out.add(toVO(cfg, false));
        }
        return out;
    }

    @Override
    public AcpAgentDtos.AgentVO getDetail(Long id) {
        return toVO(requireEntity(id), true);
    }

    @Override
    public AcpAgentConfig getEntity(Long id) {
        return id == null ? null : mapper.selectById(id);
    }

    @Override
    public AcpAgentConfig findDelegatable(String target) {
        if (target == null || target.isBlank()) {
            return null;
        }
        AcpAgentConfig cfg;
        try {
            cfg = mapper.selectById(Long.parseLong(target.trim()));
        } catch (NumberFormatException e) {
            cfg = mapper.selectByName(target.trim());
        }
        return (cfg == null || !Boolean.TRUE.equals(cfg.getEnabled())) ? null : cfg;
    }

    @Override
    public List<AcpAgentDtos.DelegatableVO> listDelegatable() {
        List<AcpAgentDtos.DelegatableVO> out = new ArrayList<>();
        for (AcpAgentConfig cfg : mapper.selectEnabled()) {
            AcpConnectionState state = liveState(cfg);
            boolean busy = liveBusy(cfg.getId());
            AcpAgentDtos.DelegatableVO vo = new AcpAgentDtos.DelegatableVO();
            vo.setId(cfg.getId());
            vo.setName(cfg.getName());
            vo.setState(state.name());
            vo.setBusy(busy);
            vo.setSelectable(state == AcpConnectionState.CONNECTED && !busy);
            vo.setReason(reasonOf(state, busy));
            out.add(vo);
        }
        return out;
    }

    private static String reasonOf(AcpConnectionState state, boolean busy) {
        if (state == AcpConnectionState.CONNECTED) {
            return busy ? "该外部智能体正在执行任务" : null;
        }
        return switch (state) {
            case DISABLED -> "已停用";
            case CONNECTING -> "正在连接…";
            case DISCONNECTING -> "正在断开…";
            case FAILED -> "连接失败";
            default -> "该外部智能体尚未连接";
        };
    }

    // ==================== 写 ====================

    @Override
    @Transactional
    public AcpAgentDtos.AgentVO create(AcpAgentDtos.SaveRequest req) {
        validate(req, true);
        AcpAgentConfig cfg = new AcpAgentConfig();
        cfg.setName(req.getName().trim());
        cfg.setDescription(req.getDescription());
        cfg.setCommand(req.getCommand().trim());
        cfg.setArgs(AcpAgentConfigCodec.toJsonArray(req.getArgs()));
        cfg.setEnv(AcpAgentConfigCodec.mergeEnv(null, req.getEnv()));
        cfg.setWorkDir(req.getWorkDir().trim());
        cfg.setPermissionLevel(normalizePermission(req.getPermissionLevel()));
        cfg.setConnectTimeoutSec(req.getConnectTimeoutSec() == null
                ? DEFAULT_CONNECT_TIMEOUT : req.getConnectTimeoutSec());
        cfg.setTaskTimeoutSec(req.getTaskTimeoutSec() == null
                ? DEFAULT_TASK_TIMEOUT : req.getTaskTimeoutSec());
        boolean enabled = Boolean.TRUE.equals(req.getEnabled());
        cfg.setEnabled(enabled);
        cfg.setAutoConnect(req.getAutoConnect() == null || req.getAutoConnect());
        cfg.setLastStatus(enabled ? AcpConnectionState.IDLE.name() : AcpConnectionState.DISABLED.name());
        cfg.setCreatedAt(LocalDateTime.now());
        cfg.setUpdatedAt(LocalDateTime.now());
        mapper.insert(cfg);
        log.info("[ACP] 新建外部 ACP Agent 配置: id={}, name={}", cfg.getId(), cfg.getName());
        return toVO(cfg, true);
    }

    @Override
    @Transactional
    public AcpAgentDtos.AgentVO update(Long id, AcpAgentDtos.SaveRequest req) {
        AcpAgentConfig existing = requireEntity(id);
        validate(req, false);
        AcpAgentConfig patch = new AcpAgentConfig();
        patch.setId(id);
        if (isNotBlank(req.getName()) && !req.getName().trim().equals(existing.getName())) {
            AcpAgentConfig dup = mapper.selectByName(req.getName().trim());
            if (dup != null && !dup.getId().equals(id)) {
                throw new IllegalArgumentException("名称已存在：" + req.getName().trim());
            }
            patch.setName(req.getName().trim());
        }
        if (req.getDescription() != null) {
            patch.setDescription(req.getDescription());
        }
        if (isNotBlank(req.getCommand())) {
            patch.setCommand(req.getCommand().trim());
        }
        if (req.getArgs() != null) {
            patch.setArgs(AcpAgentConfigCodec.toJsonArray(req.getArgs()));
        }
        if (req.getEnv() != null && !req.getEnv().isEmpty()) {
            patch.setEnv(AcpAgentConfigCodec.mergeEnv(existing.getEnv(), req.getEnv()));
        }
        if (isNotBlank(req.getWorkDir())) {
            patch.setWorkDir(req.getWorkDir().trim());
        }
        if (isNotBlank(req.getPermissionLevel())) {
            patch.setPermissionLevel(normalizePermission(req.getPermissionLevel()));
        }
        if (req.getConnectTimeoutSec() != null) {
            patch.setConnectTimeoutSec(req.getConnectTimeoutSec());
        }
        if (req.getTaskTimeoutSec() != null) {
            patch.setTaskTimeoutSec(req.getTaskTimeoutSec());
        }
        if (req.getEnabled() != null) {
            patch.setEnabled(req.getEnabled());
        }
        if (req.getAutoConnect() != null) {
            patch.setAutoConnect(req.getAutoConnect());
        }
        patch.setUpdatedAt(LocalDateTime.now());
        mapper.update(patch);
        log.info("[ACP] 更新外部 ACP Agent 配置: id={}", id);
        return toVO(mapper.selectById(id), true);
    }

    @Override
    @Transactional
    public AcpAgentConfig delete(Long id) {
        AcpAgentConfig existing = requireEntity(id);
        mapper.delete(id);
        log.info("[ACP] 删除外部 ACP Agent 配置: id={}, name={}", id, existing.getName());
        return existing;
    }

    @Override
    @Transactional
    public AcpAgentDtos.AgentVO setEnabled(Long id, boolean enabled) {
        requireEntity(id);
        mapper.updateEnabled(id, enabled,
                enabled ? AcpConnectionState.IDLE.name() : AcpConnectionState.DISABLED.name());
        log.info("[ACP] 外部 ACP Agent {}: id={}", enabled ? "启用" : "停用", id);
        return toVO(mapper.selectById(id), true);
    }

    // ==================== 内部 ====================

    private AcpAgentDtos.AgentVO toVO(AcpAgentConfig cfg, boolean detail) {
        AcpAgentDtos.AgentVO vo = new AcpAgentDtos.AgentVO();
        vo.setId(cfg.getId());
        vo.setName(cfg.getName());
        vo.setDescription(cfg.getDescription());
        List<String> argsLines = AcpAgentConfigCodec.parseArgs(cfg.getArgs());
        vo.setCommandSummary(AcpAgentConfigCodec.summary(cfg.getCommand(), argsLines));
        vo.setPermissionLevel(cfg.getPermissionLevel());
        vo.setEnabled(Boolean.TRUE.equals(cfg.getEnabled()));
        vo.setAutoConnect(cfg.getAutoConnect() == null || cfg.getAutoConnect());
        AcpConnectionState state = liveState(cfg);
        vo.setState(state.name());
        AcpLinkState link = link();
        if (state == AcpConnectionState.FAILED && link != null) {
            vo.setFailureKind(link.failureKindOf(cfg.getId()));
            vo.setFailureReason(link.failureReasonOf(cfg.getId()));
        }
        vo.setConnectTimeoutSec(cfg.getConnectTimeoutSec() == null
                ? DEFAULT_CONNECT_TIMEOUT : cfg.getConnectTimeoutSec());
        vo.setTaskTimeoutSec(cfg.getTaskTimeoutSec() == null
                ? DEFAULT_TASK_TIMEOUT : cfg.getTaskTimeoutSec());
        vo.setBusy(link != null && link.busyOf(cfg.getId()));
        vo.setRunningCallId(link == null ? null : link.runningCallIdOf(cfg.getId()));
        vo.setWorkDir(cfg.getWorkDir());

        List<AcpAgentDtos.EnvKeyVO> envKeys = AcpAgentConfigCodec.parseEnvKeys(cfg.getEnv());
        vo.setHasEnv(!envKeys.isEmpty());
        vo.setEnvCount(envKeys.size());
        vo.setSecretCount((int) envKeys.stream().filter(AcpAgentDtos.EnvKeyVO::isSecret).count());
        if (detail) {
            vo.setArgsLines(argsLines);
            vo.setEnvKeys(envKeys);
        }
        return vo;
    }

    /**
     * 实时六态（BUG-05 / BUG-06 修正）：**开关是权威**。
     *
     * <ul>
     *   <li>BUG-05：{@code enabled=false} → 优先返回 {@code DISABLED}（内存态可能停在 IDLE）；
     *       只保留 {@code DISCONNECTING} 这个进行态给用户看。</li>
     *   <li>BUG-06：{@code enabled=true} 时**不能信内存里的 {@code DISABLED}** —— 它是「上次停用」的残留
     *       （{@code setEnabled(true)} 只写库，不会清连接管理器的内存态），否则 enable 的响应快照会出现
     *       {@code enabled:true} 与 {@code state:DISABLED} 矛盾（约 1.8s 后才自愈）。此时回退 {@code lastStatus}。
     *       注意：只排除 {@code DISABLED} 一个值 —— {@code CONNECTING/CONNECTED/FAILED/IDLE} 都是真实运行态，照旧采用。</li>
     * </ul>
     */
    private AcpConnectionState liveState(AcpAgentConfig cfg) {
        AcpLinkState link = link();
        AcpConnectionState mem = link == null ? null : link.stateOf(cfg.getId());
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            return mem == AcpConnectionState.DISCONNECTING
                    ? AcpConnectionState.DISCONNECTING
                    : AcpConnectionState.DISABLED;
        }
        if (mem != null && mem != AcpConnectionState.DISABLED) {
            return mem;
        }
        return AcpConnectionState.of(cfg.getLastStatus() == null ? "IDLE" : cfg.getLastStatus());
    }

    private boolean liveBusy(Long id) {
        AcpLinkState link = link();
        return link != null && link.busyOf(id);
    }

    private AcpLinkState link() {
        return linkStates == null ? null : linkStates.getIfAvailable();
    }

    private AcpAgentConfig requireEntity(Long id) {
        AcpAgentConfig cfg = id == null ? null : mapper.selectById(id);
        if (cfg == null) {
            throw new IllegalArgumentException("外部 ACP Agent 配置不存在: " + id);
        }
        return cfg;
    }

    private void validate(AcpAgentDtos.SaveRequest req, boolean create) {
        if (req == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        if (create) {
            if (!isNotBlank(req.getName())) {
                throw new IllegalArgumentException("名称不能为空");
            }
            if (!isNotBlank(req.getCommand())) {
                throw new IllegalArgumentException("启动命令不能为空");
            }
            if (!isNotBlank(req.getWorkDir())) {
                throw new IllegalArgumentException("工作目录不能为空");
            }
            if (!Boolean.TRUE.equals(req.getRiskAcknowledged())) {
                throw new IllegalArgumentException("保存启动命令需要一次性风险确认（riskAcknowledged=true）");
            }
            if (mapper.selectByName(req.getName().trim()) != null) {
                throw new IllegalArgumentException("名称已存在：" + req.getName().trim());
            }
        }
        if (req.getName() != null && req.getName().trim().length() > 100) {
            throw new IllegalArgumentException("名称过长（最多 100 字符）");
        }
        if (isNotBlank(req.getWorkDir())) {
            Path p = Path.of(req.getWorkDir().trim());
            if (!p.isAbsolute()) {
                throw new IllegalArgumentException("工作目录必须是绝对路径：" + req.getWorkDir());
            }
            if (!Files.isDirectory(p)) {
                throw new IllegalArgumentException("工作目录不存在或不是目录：" + req.getWorkDir());
            }
        }
        if (req.getConnectTimeoutSec() != null
                && (req.getConnectTimeoutSec() < 5 || req.getConnectTimeoutSec() > 300)) {
            throw new IllegalArgumentException("连接超时需在 5~300 秒之间");
        }
        if (req.getTaskTimeoutSec() != null
                && (req.getTaskTimeoutSec() < 30 || req.getTaskTimeoutSec() > 3600)) {
            throw new IllegalArgumentException("单任务超时需在 30~3600 秒之间");
        }
        if (req.getEnv() != null) {
            Set<String> keys = new HashSet<>();
            for (AcpAgentDtos.EnvVar e : req.getEnv()) {
                if (e == null || !isNotBlank(e.getKey())) {
                    throw new IllegalArgumentException("环境变量键不能为空");
                }
                if (!keys.add(e.getKey().trim())) {
                    throw new IllegalArgumentException("环境变量键重复：" + e.getKey());
                }
            }
        }
    }

    private static boolean isNotBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String normalizePermission(String level) {
        if (!isNotBlank(level)) {
            return DEFAULT_PERMISSION;
        }
        String v = level.trim().toUpperCase();
        if (!"MANUAL".equals(v) && !"AUTO".equals(v)) {
            throw new IllegalArgumentException("权限档位仅支持 MANUAL / AUTO：" + level);
        }
        return v;
    }
}
