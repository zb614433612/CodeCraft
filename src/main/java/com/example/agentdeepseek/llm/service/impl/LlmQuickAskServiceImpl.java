package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.model.dto.QuickAskCommand;
import com.example.agentdeepseek.llm.model.vo.QuickAskResultVO;
import com.example.agentdeepseek.llm.model.vo.QuickAskUsageVO;
import com.example.agentdeepseek.llm.service.LlmQuickAskService;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.TokenUsageParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/**
 * 一次性短文本补全门面实现（桌宠对话 / 主动短句用）。
 *
 * <p><b>本类不得 import 任何 {@code com.example.agentdeepseek.cost.*}</b>：
 * {@code llm} 域在依赖矩阵里只有 {@code ops + platform}，R6 按 import 全域判、不区分子包；
 * 取用量字段这一步下沉到已豁免的 {@link TokenUsageParser#toQuickAskUsage} 上。</p>
 */
@Slf4j
@Service
public class LlmQuickAskServiceImpl implements LlmQuickAskService {

    private final LLMClientManager llmClientManager;
    private final TokenUsageParser tokenUsageParser;

    public LlmQuickAskServiceImpl(LLMClientManager llmClientManager, TokenUsageParser tokenUsageParser) {
        this.llmClientManager = llmClientManager;
        this.tokenUsageParser = tokenUsageParser;
    }

    @Override
    public QuickAskResultVO ask(QuickAskCommand cmd) {
        long start = System.currentTimeMillis();
        String provider = null;
        String model = null;
        try {
            if (cmd == null || cmd.getUserText() == null || cmd.getUserText().isBlank()) {
                return QuickAskResultVO.fail("BAD_REQUEST", null, null, 0L);
            }
            /*
              用 getFirstProviderCode() 判「有没有配 provider」而不是 getFirstClient()：
              后者在"一个 provider 都没配"时会造一个兜底 DeepSeek 客户端（LLMClientManager:269-283），
              拿它判存在性会得出"有 provider"的错误结论。
            */
            // 调用方指定的 Provider（桌宠「模型选择」）：当前启用（configMap 中有）才用；
            // 空 / 已停用 / 已删除 → 回退到第一个可用 Provider（与改动前行为一致）
            String wantedProvider = trimToNull(cmd.getProvider(), 64);
            boolean providerMatched = wantedProvider != null
                    && llmClientManager.getProviderConfig(wantedProvider) != null;
            if (providerMatched) {
                provider = wantedProvider;
            } else {
                if (wantedProvider != null) {
                    log.info("[llm] quick-ask 指定的 Provider[{}] 不可用（未启用或已删除），回退默认", wantedProvider);
                }
                provider = llmClientManager.getFirstProviderCode();
            }
            if (provider == null || provider.isBlank()) {
                log.warn("[llm] quick-ask 未配置任何 Provider");
                return QuickAskResultVO.fail("NO_PROVIDER", null, null, elapsed(start));
            }
            // 指定模型优先；空 → 该 Provider 的默认模型。
            // ⚠ 指定的 Provider 被回退时，它对应的模型名不能再沿用（跨 Provider 错配会直接 400）→ 一并回退默认。
            String wantedModel = (wantedProvider == null || providerMatched) ? trimToNull(cmd.getModel(), 128) : null;
            model = wantedModel != null ? wantedModel : llmClientManager.getDefaultModel(provider);
            if (model == null || model.isBlank()) {
                log.warn("[llm] quick-ask Provider[{}] 无默认模型", provider);
                return QuickAskResultVO.fail("NO_PROVIDER", provider, null, elapsed(start));
            }
            LLMClient client = llmClientManager.resolveClientByCode(provider);
            if (client == null) {
                return QuickAskResultVO.fail("NO_PROVIDER", provider, model, elapsed(start));
            }

            List<Map<String, Object>> messages = buildMessages(cmd);
            long timeoutMs = cmd.getTimeoutMs() > 0 ? cmd.getTimeoutMs() : 8000L;
            Map<String, Object> body = client.buildRequestBody(
                    messages, model, cmd.getTemperature(), "non-thinking", false, null);   // tools 恒 null
            if (cmd.getMaxTokens() > 0) {
                body.put("max_tokens", cmd.getMaxTokens());
            }

            ZonedDateTime requestTime = ZonedDateTime.now();
            String response = client.blockingChat(body, Duration.ofMillis(timeoutMs));
            String content = client.extractContentFromBlockingResponse(response);
            if (content == null || content.trim().isEmpty()) {
                log.warn("[llm] quick-ask 模型返回空内容 provider={} model={}", provider, model);
                return QuickAskResultVO.fail("EMPTY_REPLY", provider, model, elapsed(start));
            }

            QuickAskUsageVO usage = null;
            try {
                TokenUsageParser.UsageSnapshot snap =
                        tokenUsageParser.parseFrame(null, response, client.getUsageProtocol());
                if (snap != null) {
                    usage = tokenUsageParser.toQuickAskUsage(provider, model, snap, requestTime);
                }
            } catch (Exception e) {
                // 用量解析失败不影响正文：只是这次不记账
                log.warn("[llm] quick-ask 用量解析失败（忽略）: {}", e.getMessage());
            }

            QuickAskResultVO vo = new QuickAskResultVO();
            vo.setSuccess(true);
            vo.setContent(content.trim());
            vo.setProvider(provider);
            vo.setModel(model);
            vo.setUsage(usage);
            vo.setElapsedMs(elapsed(start));
            log.info("[llm] quick-ask ok provider={} model={} elapsed={}ms", provider, model, vo.getElapsedMs());
            return vo;
        } catch (Exception e) {
            // blockingChat 把超时包成运行时异常（或其它），这里统一判定，绝不把异常抛到外层
            boolean timeout = e instanceof TimeoutException
                    || e.getClass().getSimpleName().toLowerCase().contains("timeout")
                    || (e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout"));
            log.warn("[llm] quick-ask 失败 provider={} model={} reason={}", provider, model, e.getMessage());
            // ★ REQ-20261220-003（PM Q4）：402 余额不足单独归一（必须在 timeout 判定之前 —— 402 不该被归成 TIMEOUT）
            if (isInsufficientBalance(e)) {
                return QuickAskResultVO.fail("INSUFFICIENT_BALANCE", provider, model, elapsed(start));
            }
            return QuickAskResultVO.fail(timeout ? "TIMEOUT" : "UPSTREAM_ERROR", provider, model, elapsed(start));
        }
    }

    /**
     * 402 余额不足识别（REQ-20261220-003 · PM Q4）：provider 的原始错误只活在异常链里
     * （{@code QuickAskResultVO.error} 只装枚举码）→ 沿 {@code getMessage()} + 逐层 {@code getCause()} 拼串匹配。
     *
     * <p>约束：<b>最多 8 层 且 Set 防环</b>（成环的 cause 链 / 各层 message 全空时也能终止）；忽略大小写；
     * 只新增取值、不改写任何既有取值语义（原 4 个 reason 不变）。</p>
     */
    private static boolean isInsufficientBalance(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Set<Throwable> seen = new HashSet<>();
        int depth = 0;
        for (Throwable t = e; t != null && depth < 8 && seen.add(t); t = t.getCause(), depth++) {
            if (t.getMessage() != null) {
                sb.append(t.getMessage()).append('\n');
            }
        }
        String s = sb.toString().toLowerCase();
        return s.contains("402") || s.contains("payment_required")
                || s.contains("insufficient balance") || s.contains("insufficient_balance_error");
    }

    private List<Map<String, Object>> buildMessages(QuickAskCommand cmd) {
        List<Map<String, Object>> messages = new ArrayList<>();
        if (cmd.getSystemPrompt() != null && !cmd.getSystemPrompt().isBlank()) {
            Map<String, Object> sys = new HashMap<>();
            sys.put("role", "system");
            sys.put("content", cmd.getSystemPrompt());
            messages.add(sys);
        }
        if (cmd.getHistory() != null) {
            for (QuickAskCommand.HistoryTurn turn : cmd.getHistory()) {
                if (turn == null || turn.getContent() == null || turn.getContent().isBlank()) {
                    continue;
                }
                Map<String, Object> m = new HashMap<>();
                m.put("role", "assistant".equals(turn.getRole()) ? "assistant" : "user");
                m.put("content", turn.getContent());
                messages.add(m);
            }
        }
        Map<String, Object> user = new HashMap<>();
        user.put("role", "user");
        user.put("content", cmd.getUserText());
        messages.add(user);
        return messages;
    }

    private static long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }

    /** 去空白 + 截断到上限；空白 → null（长度上限是防恶意超长串，不参与业务语义） */
    private static String trimToNull(String v, int maxLen) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        if (t.isEmpty()) {
            return null;
        }
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
