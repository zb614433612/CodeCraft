package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户活动检测（系统级键鼠输入前的「空闲间隔」门禁）。
 *
 * <p><b>为什么需要它</b>：java.awt.Robot 的系统级键鼠走的是真实桌面输入队列 —— 用户正在
 * 打字 / 挪鼠标时，我们的点击会落在他们自己的操作中间，既打断用户，也可能让他们那次点击
 * 失效。这里读一次系统上次输入时间（{@code GetLastInputInfo}），要求最近一小段时间内没有
 * 用户输入；等不到就放弃本轮（把原因说清楚），让模型改用后台投递或语义动作，而不是硬抢。</p>
 *
 * <p><b>读不到怎么办</b>：非 Windows / 脚本失败一律返回 {@code idleMs = -1}，视为「不阻断」——
 * 门禁的语义是「有依据时才让路」，不能因为读不到读数就把正常操作卡死。</p>
 *
 * <p>读数由常驻 worker 进程里的 {@code win-idle.ps1} 产出（与其它 UIA 脚本同一进程，
 * 不额外起 powershell.exe）。</p>
 */
@Slf4j
@Component
public class DesktopUserActivity {

    /** 内嵌脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-idle.ps1";

    /** 脚本执行超时（毫秒；脚本只做一次 P/Invoke，留足余量） */
    private static final long TIMEOUT_MS = 4000L;

    /** 等待期间单次休眠上限（毫秒）——兼顾响应速度与不空转 */
    private static final long MAX_SLEEP_STEP_MS = 150L;

    private final ObjectMapper objectMapper;

    private final UiaScriptRunner scriptRunner;

    public DesktopUserActivity(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /**
     * 空闲等待结果。
     *
     * @param ok     是否可派发（true = 已等到空闲，或读不到读数时的放行）
     * @param idleMs 最后一次读数（-1 = 读不到）
     * @param detail 附加说明（空串=正常；{@code still-active}=等超时；其它=中断/异常）
     */
    public record WaitResult(boolean ok, long idleMs, String detail) {
    }

    /** 空闲读数来源（供测试注入假读数） */
    @FunctionalInterface
    public interface IdleSource {
        long idleMs();
    }

    /**
     * 读取距最近一次用户键鼠输入的毫秒数。
     *
     * @return 毫秒数；非 Windows / 读取失败返回 -1
     */
    public long idleMs() {
        if (!DesktopPlatforms.isWindows()) {
            return -1L;
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-idle-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result run = scriptRunner.execute(
                    "winidle", SCRIPT_RESOURCE, "codecraft-win-idle-", params, TIMEOUT_MS);
            if (!run.ok()) {
                log.debug("用户空闲脚本执行失败: {}", run.error());
                return -1L;
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return -1L;
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            return root.path("idleMs").asLong(-1L);
        } catch (Exception e) {
            log.debug("用户空闲读数异常: {}", e.getMessage());
            return -1L;
        } finally {
            if (outFile != null) {
                try {
                    Files.deleteIfExists(outFile);
                } catch (Exception ignored) {
                    // 临时文件清理失败不影响主链
                }
            }
        }
    }

    /**
     * 等待一段空闲间隔：若用户仍在操作，最多等 {@code maxWaitMs} 毫秒。
     *
     * @param quietMs   要求的最小空闲间隔（毫秒；≤0 表示不检查）
     * @param maxWaitMs 最多等待多久（毫秒）
     * @return 等待结果（{@link WaitResult#ok()} 为 false 时调用方必须放弃本次系统输入）
     */
    public WaitResult awaitQuiet(int quietMs, int maxWaitMs) {
        return awaitQuiet(this::idleMs, quietMs, maxWaitMs);
    }

    /**
     * 等待空闲间隔的纯逻辑实现（读数来源可注入，供单测）。
     *
     * <p>读不到读数（-1）直接放行：门禁只在有依据时生效，不因探测失败而卡死主链。</p>
     */
    static WaitResult awaitQuiet(IdleSource source, int quietMs, int maxWaitMs) {
        int quiet = Math.max(0, quietMs);
        int wait = Math.max(0, maxWaitMs);
        long deadline = System.currentTimeMillis() + wait;
        long idle = source.idleMs();
        if (idle < 0) {
            return new WaitResult(true, -1L, "idle-unavailable");
        }
        while (idle < quiet) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                return new WaitResult(false, idle, "still-active");
            }
            long step = Math.min(MAX_SLEEP_STEP_MS, Math.max(20L, quiet - idle));
            step = Math.min(step, remaining);
            try {
                Thread.sleep(Math.max(1L, step));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new WaitResult(false, idle, "interrupted");
            }
            idle = source.idleMs();
            if (idle < 0) {
                return new WaitResult(true, -1L, "idle-unavailable");
            }
        }
        return new WaitResult(true, idle, "");
    }
}
