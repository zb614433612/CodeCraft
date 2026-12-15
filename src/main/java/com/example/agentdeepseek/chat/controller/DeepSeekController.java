package com.example.agentdeepseek.chat.controller;

import com.example.agentdeepseek.chat.model.dto.ChatRequest;
import com.example.agentdeepseek.chat.model.dto.PendingQuestion;
import com.example.agentdeepseek.chat.model.entity.AgentTask;
import com.example.agentdeepseek.chat.service.AttachmentReaderService;
import com.example.agentdeepseek.chat.service.AttachmentStore;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.chat.service.SupplementStore;
import com.example.agentdeepseek.chat.service.impl.CompactionService;
import com.example.agentdeepseek.util.SseBatchUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.servlet.http.HttpServletRequest;
import reactor.core.publisher.Flux;

import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;


/**
 * DeepSeek API流式响应控制器
 * 提供调用DeepSeek V4-Pro模型的流式接口
 */
@Slf4j
@RestController
@RequestMapping("/api/deepseek")
@Tag(name = "DeepSeek API", description = "DeepSeek V4-Pro模型流式响应接口")
public class DeepSeekController {

    private final DeepSeekService deepSeekService;
    private final PendingQuestionStore pendingQuestionStore;
    private final AttachmentReaderService attachmentReaderService;
    private final AttachmentStore attachmentStore;
    private final SupplementStore supplementStore;
    private final CompactionService compactionService;

    public DeepSeekController(DeepSeekService deepSeekService,
                               PendingQuestionStore pendingQuestionStore,
                               AttachmentReaderService attachmentReaderService,
                               AttachmentStore attachmentStore,
                               SupplementStore supplementStore,
                               CompactionService compactionService) {
        this.deepSeekService = deepSeekService;
        this.pendingQuestionStore = pendingQuestionStore;
        this.attachmentReaderService = attachmentReaderService;
        this.attachmentStore = attachmentStore;
        this.supplementStore = supplementStore;
        this.compactionService = compactionService;
    }

    /**
     * 流式聊天接口
     * 接收用户消息并返回DeepSeek模型的流式响应
     *
     * @param request 聊天请求，包含消息内容
     * @param httpServletRequest HTTP请求对象，用于获取用户ID
     * @return Server-Sent Events流
     */
    @Operation(summary = "流式聊天", description = "调用DeepSeek V4-Pro模型进行流式聊天")
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> streamChat(
            @Parameter(description = "聊天请求，包含消息内容")
            @RequestBody ChatRequest request,
            HttpServletRequest httpServletRequest) {

        log.info("收到流式聊天请求: {}", request.getMessage());

        // 从请求属性中获取用户ID
        Long userId = (Long) httpServletRequest.getAttribute("userId");
        request.setUserId(userId);
        log.debug("设置用户ID: {}", userId);

        // 调用服务层获取流式响应（M5：SSE 传输层聚合——窗口内多事件合并为一帧推送）
        return SseBatchUtil.batch(deepSeekService.streamChat(request))
                .map(chunk -> ServerSentEvent.builder(chunk).build())
                .doOnError(error -> log.error("DeepSeek API调用失败", error))
                .doOnComplete(() -> log.info("流式响应完成"));
    }

    /**
     * 回答 ask_user 问题
     * action 取值：approve（同意）/ approve_all（全部同意，本会话持续有效）/ reject（拒绝）/ custom（其他，需输入消息）
     */
    @Operation(summary = "回答ask_user问题", description = "用户回答LLM提出的问题，回答会传递给正在等待的流")
    @PostMapping("/answer")
    public Map<String, Object> answerQuestion(@RequestBody Map<String, String> body) {
        String uuid = body.get("uuid");
        String answer = body.get("answer");
        String action = body.get("action");

        if (uuid == null || uuid.isEmpty() || answer == null) {
            return Map.of("success", false, "error", "缺少必要参数 uuid 或 answer");
        }

        PendingQuestion pq = pendingQuestionStore.get(uuid);
        if (pq == null) {
            log.warn("问题不存在或已超时: uuid={}", uuid);
            return Map.of("success", false, "error", "问题不存在或已超时，请重新发送消息");
        }

        // 默认 action 为 approve（兼容旧版本前端）
        if (action == null || action.isEmpty()) {
            action = "approve";
        }

        // 将 action 和 answer 组合后传递给等待的流
        // 格式: "__ACTION__:actionType:userMessage"
        String combined = "__ACTION__:" + action + ":" + (answer != null ? answer : "");

        // 完成 CompletableFuture，唤醒等待的流
        boolean completed = pq.getFuture().complete(combined);
        if (!completed) {
            log.warn("问题已被回答: uuid={}", uuid);
            return Map.of("success", false, "error", "该问题已被回答过");
        }

        pendingQuestionStore.remove(uuid);
        // 同步清除 agent_task 表的待审批问题（防止重连时 checkActiveTask 返回过期 uuid 重复弹窗；
        // 此前清表只靠流内 flatMapMany 异步执行，存在授权后切页仍读到脏数据的窗口）
        Long conversationId = pq.getConversationId();
        if (conversationId != null) {
            deepSeekService.clearPendingQuestion(conversationId);
        }
        log.info("用户回答了问题: uuid={}, action={}, answer={}, conversationId={}", uuid, action, answer, conversationId);
        return Map.of("success", true);
    }

    /**
     * 补充需求（中途注入）
     * 用户在 AI 执行过程中主动发送补充需求，不走 cancel+rebuild 流程，
     * 而是将消息注入到正在执行的 ToolLoop 中。
     */
    @Operation(summary = "补充需求", description = "在AI执行过程中补充需求，消息会注入到当前ToolLoop的下一轮迭代中")
    @PostMapping("/supplement")
    public Map<String, Object> supplement(@RequestBody Map<String, String> body) {
        String conversationIdStr = body.get("conversationId");
        String message = body.get("message");

        if (conversationIdStr == null || conversationIdStr.isEmpty() || message == null || message.trim().isEmpty()) {
            return Map.of("success", false, "error", "缺少必要参数 conversationId 或 message");
        }

        Long conversationId;
        try {
            conversationId = Long.parseLong(conversationIdStr);
        } catch (NumberFormatException e) {
            return Map.of("success", false, "error", "conversationId 格式不正确");
        }

        // 检查是否有正在运行的任务（软检查，仅记日志，不阻塞补充消息入队）
        // 因为 agent_task 表查询可能存在边界条件（INSERT 延迟/失败但 toolLoop 仍在运行等），
        // 补充消息放入 SupplementStore 队列后，运行中的 toolLoop 会自动消费，不在运行的会被下次清理。
        AgentTask task = deepSeekService.getActiveTask(conversationId);
        if (task == null) {
            log.warn("getActiveTask 返回 null，但补充消息仍会入队: conversationId={}", conversationId);
        }

        // 将补充消息放入队列，ToolLoop 下一轮迭代会自动取出
        supplementStore.offer(conversationId, message.trim());
        log.info("用户补充需求: conversationId={}, message={}", conversationId, message);
        return Map.of("success", true, "message", "补充需求已发送，AI 将在下一轮处理中收到");
    }

    // ===== 上下文压缩状态 =====

    /**
     * 查询会话的上下文压缩状态。
     *
     * <p>异步预压缩发生在一次请求结束之后，SSE 已关闭，前端无法收到事件；
     * 通过轮询该接口感知「压缩仍在进行」，并在此期间锁定该会话输入，
     * 避免用户在压缩中途继续发任务、与压缩并发改写同一段前缀。</p>
     */
    @Operation(summary = "查询压缩状态", description = "前端轮询异步压缩是否仍在进行，用于锁定会话输入")
    @GetMapping("/compaction/status")
    public Map<String, Object> getCompactionStatus(@RequestParam Long conversationId) {
        CompactionService.CompactionRuntimeStatus status = compactionService.getRuntimeStatus(conversationId);
        Map<String, Object> result = new HashMap<>();
        result.put("compacting", status.compacting());
        result.put("elapsedSec", status.elapsedSeconds());
        result.put("phase", status.phase() != null ? status.phase() : "");
        // 批次进度（2026-12-05）：用户能把「在动」与「卡死」区分开；0 表示无批次信息
        result.put("batch", status.batch());
        result.put("totalBatches", status.totalBatches());
        return result;
    }

    /**
     * 查询压缩详情（聊天页「上下文」面板）。
     *
     * <p>返回阈值配置、窗口上限、运行状态与失败/熔断状态 —— 前端据此展示
     * 「到达上限的百分比」「距自动压缩还差多少」「自动压缩为什么失败」。</p>
     *
     * @param conversationId 会话 ID
     * @param providerCode   Provider 编码（决定窗口上限，可选）
     */
    @Operation(summary = "查询压缩详情", description = "返回阈值配置、窗口上限、熔断与最近失败原因，用于聊天页上下文面板")
    @GetMapping("/compaction/detail")
    public CompactionService.CompactionDetail getCompactionDetail(
            @RequestParam Long conversationId,
            @RequestParam(required = false) String providerCode) {
        return compactionService.getDetail(conversationId, providerCode);
    }

    /**
     * 手动触发一次压缩（用户点「立即整理上下文」）。
     *
     * <p>忽略阈值与冷却、清除失败熔断；压缩在后台线程执行，接口立即返回，
     * 前端轮询 {@code /compaction/status} 或 {@code /compaction/detail} 获取进度。</p>
     */
    @Operation(summary = "手动触发压缩", description = "忽略阈值与冷却立即压一次；后台执行，前端轮询状态获取进度")
    @PostMapping("/compaction/compact")
    public Map<String, Object> triggerCompaction(
            @RequestParam Long conversationId,
            @RequestParam(required = false) String providerCode) {
        boolean accepted = compactionService.compactNow(conversationId, providerCode);
        Map<String, Object> result = new HashMap<>();
        result.put("accepted", accepted);
        result.put("message", accepted ? "已开始整理上下文" : "压缩未启用或该会话已有压缩任务在进行中");
        return result;
    }

    // ===== 后台任务管理 =====

    /**
     * 检查会话是否有正在运行的后台任务
     */
    @Operation(summary = "检查活跃任务", description = "查询指定会话是否有正在执行的后台任务，包含待审批问题信息（用于页面刷新后重连展示审批对话框）")
    @GetMapping("/task/{conversationId}")
    public Map<String, Object> getActiveTask(@PathVariable Long conversationId) {
        AgentTask task = deepSeekService.getActiveTask(conversationId);
        if (task != null) {
            Map<String, Object> result = new HashMap<>();
            result.put("active", true);
            result.put("taskId", task.getId());
            result.put("status", task.getStatus());
            result.put("iteration", task.getIteration());
            result.put("eventCount", task.getEventCount());
            // 当前最新事件序号：前端重连时作为 cursor，后端只推 seq > cursor 的增量事件
            result.put("seq", deepSeekService.getLatestEventSeq(conversationId));
            /*
              本轮任务的真实开始时间（agent_task.created_at）。

              前端「执行用时」原先只在页面里 Date.now() 起算，切走再回来就从 0 重来；
              刷新页面重连时更是完全拿不到起点。把库里的开始时间回给前端，
              计时就变成「这条任务跑了多久」，与页面生命周期无关。
              格式对齐前端 parseServerTime 的 yyyy-MM-dd HH:mm:ss。
             */
            result.put("startedAt", task.getCreatedAt() == null
                    ? null
                    : task.getCreatedAt().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            if (task.getPendingQuestionUuid() != null) {
                result.put("pendingQuestionUuid", task.getPendingQuestionUuid());
                result.put("pendingQuestionText", task.getPendingQuestionText());
            }
            return result;
        }
        // 无活跃任务：附带「最近一次失败任务」摘要——前端据此恢复「任务中断」提示与「一键继续」入口
        // （仅异常停止的 failed 任务返回；用户手动停止 cancelled / 正常完成 completed 不返回）
        Map<String, Object> result = new HashMap<>();
        result.put("active", false);
        // 前端用同一份类型定义解析，无活跃任务时显式给 null，避免字段缺失导致的类型分叉
        result.put("startedAt", null);
        Map<String, Object> lastTask = deepSeekService.getLastTaskSummary(conversationId);
        if (lastTask != null) {
            result.put("lastTask", lastTask);
        }
        return result;
    }

    /**
     * 订阅后台任务的事件流（用于页面刷新后重连）
     * 返回 SSE 流，与 /chat/stream 格式一致。
     * cursor 为已消费的事件序号：后端跳过 seq &lt;= cursor 的历史事件只推增量（游标续传），
     * 历史内容由前端从数据库消息记录兜底。
     */
    @Operation(summary = "订阅任务事件流", description = "重连到正在执行的后台任务，携带 cursor 只接收增量事件")
    @GetMapping(value = "/task/{conversationId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> subscribeTask(
            @PathVariable Long conversationId,
            @RequestParam(value = "cursor", required = false, defaultValue = "0") long cursor) {
        // M5：同样经 SSE 传输层聚合（重连增量流与首连格式一致）
        return SseBatchUtil.batch(deepSeekService.subscribeToTask(conversationId, cursor))
                .map(chunk -> ServerSentEvent.builder(chunk).build())
                .doOnCancel(() -> log.info("任务事件流客户端断开: conversationId={}, cursor={}", conversationId, cursor));
    }

    /**
     * 取消正在运行的后台任务
     */
    @Operation(summary = "取消后台任务")
    @PostMapping("/task/{conversationId}/cancel")
    public Map<String, Object> cancelTask(@PathVariable Long conversationId) {
        deepSeekService.cancelTask(conversationId);
        return Map.of("success", true, "message", "任务已取消");
    }


    // ===== 附件上传 =====

    /**
     * 上传附件文件
     * 接收文件并暂存到临时目录，返回 attachmentId 和元数据。
     * LLM 通过 chat_attachment 工具按需读取内容（支持PDF/Word/Excel）。
     */
    @Operation(summary = "上传附件", description = "上传文件并暂存，返回附件ID。LLM可通过 chat_attachment 工具读取内容（支持PDF/Word/Excel）")
    @PostMapping("/upload")
    public Map<String, Object> uploadAttachment(@RequestParam("file") MultipartFile file) {
        log.info("收到附件上传: fileName={}, size={}", file.getOriginalFilename(), file.getSize());

        try {
            String attachmentId = attachmentStore.store(file);
            AttachmentStore.AttachmentMeta meta = attachmentStore.getMeta(attachmentId);

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("attachmentId", attachmentId);
            response.put("fileName", meta.getFileName());
            response.put("extension", meta.getExtension());
            response.put("size", meta.getSize());
            response.put("type", meta.getType());
            return response;

        } catch (Exception e) {
            log.error("附件上传失败: {}", file.getOriginalFilename(), e);
            Map<String, Object> response = new HashMap<>();
            response.put("success", false);
            response.put("fileName", file.getOriginalFilename());
            response.put("error", "上传失败: " + e.getMessage());
            return response;
        }
    }
}
