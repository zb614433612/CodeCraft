package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.chat.model.dto.PetChatRequest;
import com.example.agentdeepseek.chat.model.vo.PetChatResponseVO;
import com.example.agentdeepseek.chat.service.PetChatService;
import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.cost.service.TokenUsageService;
import com.example.agentdeepseek.llm.model.dto.QuickAskCommand;
import com.example.agentdeepseek.llm.model.vo.QuickAskResultVO;
import com.example.agentdeepseek.llm.model.vo.QuickAskUsageVO;
import com.example.agentdeepseek.llm.service.LlmQuickAskService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 桌宠对话服务实现。
 *
 * <p>职责：组装消息（system prompt + 最近 ≤10 轮 history + user）→ 调 llm 门面 → 截断 60 字 →
 * 成功则记账（{@code conversationId=null} + {@code turnId=pet:chat|pet:proactive}）→ 返回。
 * <b>永不抛异常</b>：任何失败都转 {@code degraded=true}。</p>
 */
@Slf4j
@Service
public class PetChatServiceImpl implements PetChatService {

    /** 用户输入上限（超了 Controller 直接 400，服务层再兜一次） */
    private static final int TEXT_MAX = 200;
    /** 回复上限（01 §6.8：超 60 字截断 + "…"） */
    private static final int REPLY_MAX = 60;
    /** 历史条数上限（10 轮 = 20 条） */
    private static final int HISTORY_MAX = 20;
    /** 单条历史文本上限 */
    private static final int HISTORY_TEXT_MAX = 200;
    /** 输出 token 上限 */
    private static final int MAX_TOKENS = 200;
    /**
     * 超时（**8 秒 = 产品承诺的“8 秒内必回”**；到点就降级成预设句）。
     * ★ 08 观察 1：原为 8500ms（比承诺多 0.5s）→ 实测出现过 8.3~8.4s 才回的成功样本，
     *   与“8 秒超时”的文档口径不一致。现改成 8000ms：超过 8 秒就不再等，直接走预设句。
     */
    private static final long TIMEOUT_MS = 8000L;
    private static final double TEMPERATURE = 0.8;

    /**
     * 系统提示词（05 D5-01 定稿；01 §6.8 的 5 条要点逐条落进来）。
     * 不带工具、不带任务/代码上下文。
     */
    private static final String SYSTEM_PROMPT = """
            你是 CodeCraft 桌面上的小宠物，一只陪用户干活的桌面小伙伴。
            规则（必须全部遵守）：
            1. 每次回答不超过 2 句，总长不超过 60 字，口语化、简短，可以带一点表情符号。
            2. 你没有任何工具和权限：不要承诺任何操作，不要说「我帮你做」「已经帮你改好了」这类话。
            3. 不要输出代码块，不要输出 markdown 表格，不要用列表符号。
            4. 不确定的事就反问一句，不要编造。
            5. 不提「模型」「提示词」「上下文」「token」这类技术细节。
            """;

    /** scene=proactive 时追加（主动开口） */
    private static final String PROACTIVE_SUFFIX =
            "\n6. 这次是用户没跟你说话、你主动开口，说一句轻松的问候或提醒即可，不要提问超过一句。";

    private final LlmQuickAskService llmQuickAskService;
    private final TokenUsageService tokenUsageService;

    public PetChatServiceImpl(LlmQuickAskService llmQuickAskService, TokenUsageService tokenUsageService) {
        this.llmQuickAskService = llmQuickAskService;
        this.tokenUsageService = tokenUsageService;
    }

    @Override
    public PetChatResponseVO chat(PetChatRequest req) {
        long start = System.currentTimeMillis();
        try {
            String text = req == null || req.getText() == null ? "" : req.getText().trim();
            if (text.isEmpty()) {
                return PetChatResponseVO.degradedOf("EMPTY_REPLY", elapsed(start));
            }
            if (text.length() > TEXT_MAX) {
                text = text.substring(0, TEXT_MAX);
            }
            boolean proactive = "proactive".equals(req == null ? null : req.getScene());

            QuickAskCommand cmd = new QuickAskCommand();
            cmd.setSystemPrompt(SYSTEM_PROMPT + (proactive ? PROACTIVE_SUFFIX : ""));
            cmd.setHistory(toHistory(req));
            cmd.setUserText(text);
            cmd.setMaxTokens(MAX_TOKENS);
            cmd.setTimeoutMs(TIMEOUT_MS);
            cmd.setTemperature(TEMPERATURE);
            // 桌宠设置里选中的 Provider / 模型（空 → 后端沿用默认：第一个可用 Provider + 它的默认模型）
            cmd.setProvider(req == null ? null : req.getProvider());
            cmd.setModel(req == null ? null : req.getModel());

            QuickAskResultVO res = llmQuickAskService.ask(cmd);
            long elapsed = elapsed(start);
            if (res == null || !res.isSuccess()) {
                String reason = res == null ? "UPSTREAM_ERROR" : normalizeReason(res.getError());
                log.info("[pet] chat degraded reason={} elapsed={}ms", reason, elapsed);
                return PetChatResponseVO.degradedOf(reason, elapsed);
            }

            PetChatResponseVO vo = new PetChatResponseVO();
            vo.setReply(truncateReply(res.getContent()));
            vo.setDegraded(false);
            vo.setProvider(res.getProvider());
            vo.setModel(res.getModel());
            vo.setElapsedMs(elapsed);
            QuickAskUsageVO usage = res.getUsage();
            if (usage != null) {
                PetChatResponseVO.Tokens tokens = new PetChatResponseVO.Tokens();
                tokens.setPrompt(usage.getPromptTokens());
                tokens.setCompletion(usage.getCompletionTokens());
                tokens.setTotal(usage.getTotalTokens());
                vo.setTokens(tokens);
            }
            recordUsage(res, proactive ? "pet:proactive" : "pet:chat");
            return vo;
        } catch (Exception e) {
            // 服务层兜底：绝不把异常抛给 Controller（否则主进程会把"桌宠说话失败"当故障处理）
            log.warn("[pet] chat 异常回落: {}", e.getMessage());
            return PetChatResponseVO.degradedOf("UPSTREAM_ERROR", elapsed(start));
        }
    }

    /** 历史裁剪：只取最后 20 条（10 轮），单条截 200 字，role 非 user/pet 的丢弃 */
    private List<QuickAskCommand.HistoryTurn> toHistory(PetChatRequest req) {
        List<QuickAskCommand.HistoryTurn> out = new ArrayList<>();
        if (req == null || req.getHistory() == null || req.getHistory().isEmpty()) {
            return out;
        }
        List<PetChatRequest.PetChatTurn> src = req.getHistory();
        int from = Math.max(0, src.size() - HISTORY_MAX);
        for (int i = from; i < src.size(); i++) {
            PetChatRequest.PetChatTurn t = src.get(i);
            if (t == null || t.getText() == null || t.getText().isBlank()) {
                continue;
            }
            String role = "pet".equals(t.getRole()) ? "assistant" : ("user".equals(t.getRole()) ? "user" : null);
            if (role == null) {
                continue;
            }
            String content = t.getText().trim();
            if (content.length() > HISTORY_TEXT_MAX) {
                content = content.substring(0, HISTORY_TEXT_MAX);
            }
            out.add(new QuickAskCommand.HistoryTurn(role, content));
        }
        return out;
    }

    /** 回复截断到 60 字（超出加 "…"） */
    static String truncateReply(String reply) {
        String s = reply == null ? "" : reply.trim();
        return s.length() > REPLY_MAX ? s.substring(0, REPLY_MAX) + "…" : s;
    }

    /** 失败原因归一（llm 门面给的枚举直接用；未知值一律 UPSTREAM_ERROR） */
    static String normalizeReason(String error) {
        if (error == null) {
            return "UPSTREAM_ERROR";
        }
        return switch (error) {
            case "NO_PROVIDER", "TIMEOUT", "EMPTY_REPLY", "UPSTREAM_ERROR", "INSUFFICIENT_BALANCE" -> error;
            default -> "UPSTREAM_ERROR";
        };
    }

    /**
     * 记账：conversationId=null + turnId=pet:chat|pet:proactive（不改表、不改 Mapper）。
     * <p>没有 usage 就不落记录 —— 宁可少一条，也不要造 0 值的脏数据把成本看板搅浑。</p>
     */
    private void recordUsage(QuickAskResultVO res, String turnId) {
        QuickAskUsageVO u = res.getUsage();
        if (u == null) {
            log.warn("[pet] LLM 调用成功但未返回 usage，本次不落记录");
            return;
        }
        try {
            LlmTokenUsage e = new LlmTokenUsage();
            e.setConversationId(null);   // 桌宠对话不属于任何会话 → 不进会话级统计
            e.setTurnId(turnId);         // 来源可区分
            e.setMessageId(null);
            e.setIteration(0);
            e.setProvider(res.getProvider());
            e.setModel(res.getModel());
            e.setPromptTokens(u.getPromptTokens());
            e.setCompletionTokens(u.getCompletionTokens());
            e.setTotalTokens(u.getTotalTokens());
            e.setCacheHitTokens(u.getCacheHitTokens());
            e.setCacheMissTokens(u.getCacheMissTokens());
            e.setReasoningTokens(u.getReasoningTokens());
            e.setCostEstimate(u.getCostEstimate());
            e.setPricingPeriod(u.getPricingPeriod());
            e.setPricingVersion(u.getPricingVersion());
            e.setUnitPriceSnapshot(u.getUnitPriceSnapshot());
            e.setCreatedAt(LocalDateTime.now());
            tokenUsageService.recordUsage(e);
        } catch (Exception ex) {
            // 记账失败不能影响对话本身
            log.warn("[pet] token 记账失败（忽略）: {}", ex.getMessage());
        }
    }

    private static long elapsed(long start) {
        return System.currentTimeMillis() - start;
    }
}
