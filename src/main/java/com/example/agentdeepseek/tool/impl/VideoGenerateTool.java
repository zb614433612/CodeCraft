package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.asset.service.MediaGenerationService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 视频生成工具（阿里百炼专属，按 Credits 计费）。
 *
 * <p>固定使用能力最全的视频模型 {@code happywan}（支持文本/图片/视频/音频参考、
 * 视频编辑与延长、有声输出）；仅阿里百炼 Provider 可用。</p>
 *
 * <p>视频是异步任务：提交后返回 task_id，再轮询 {@code GET /api/v1/tasks/{task_id}}。
 * 参数校验也在异步阶段（非法参数先返回 PENDING 随后 FAILED），因此本工具会轮询并把
 * {@code output.message} 原样透出。若超过等待时间仍未完成，会返回 task_id 供稍后查询
 * （把 task_id 传给本工具即可继续查询）；完成后立即下载到
 * {@code <项目根>/.codecraft/generated-media/}（结果 URL 约 24 小时过期）。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.NETWORK, affectsData = true,
        description = "视频生成（仅阿里百炼，Credits 计费）")
public class VideoGenerateTool implements Tool {

    private static final int DEFAULT_WAIT_SECONDS = 240;
    private static final int MAX_WAIT_SECONDS = 600;
    private static final long POLL_INTERVAL_MS = 4000L;

    private final ObjectMapper objectMapper;
    private final MediaGenerationService mediaService;
    private final FileAssetService fileAssetService;

    public VideoGenerateTool(ObjectMapper objectMapper, MediaGenerationService mediaService,
                             FileAssetService fileAssetService) {
        this.objectMapper = objectMapper;
        this.mediaService = mediaService;
        this.fileAssetService = fileAssetService;
    }

    @Override
    public String getName() {
        return "video_generate";
    }

    @Override
    public String getDescription() {
        return "【适用场景】根据文字描述生成视频，或用图片/视频/音频作为参考素材生成视频（首帧、尾帧、参考图），也支持视频编辑与延长。"
                + "固定使用阿里百炼最强视频模型 " + MediaGenerationService.VIDEO_MODEL + "（支持文/图/视频/音频参考 + 编辑/延长 + 有声）。"
                + "【可用条件】仅当当前 Provider 是阿里百炼（含 Token Plan / 千问AI平台镜像 / 按量百炼）时可用；其他 Provider 下本工具不会出现在工具列表中。"
                + "【计费】按阿里百炼 Credits 计费（按次抵扣，非 token 计费），视频单次消耗高于文本对话，且随时长/分辨率上升。"
                + "【图片输入怎么传】① 用户本轮在聊天里上传的图片：上下文 [图片引用] 里有 file_asset_id，填进 first_frame_file_asset_id（首帧）或 reference_image_file_asset_ids（参考图）；"
                + "② 也支持 *_url 传图片 URL / 本地路径。"
                + "【异步】视频生成耗时较长（2 秒 480P 约 1 分钟），本工具会等待最多 wait_seconds 秒；若超时会返回 task_id，"
                + "稍后把 task_id 传给本工具即可继续查询并下载。"
                + "【可选参数】resolution（480P/720P/1080P/4K）、ratio（16:9/9:16/1:1/4:3/3:4/21:9/adaptive）、duration（-1 或 2~45 秒）、audio（是否有声）、reference_task_type（auto/reference/edit/extend）。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("description", "阿里百炼视频生成（happywan，Credits 计费）");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode prompt = properties.putObject("prompt");
        prompt.put("type", "string");
        prompt.put("description", "【生成时必填】视频描述或编辑指令；只查询已有任务（传 task_id）时可不填");

        ObjectNode taskId = properties.putObject("task_id");
        taskId.put("type", "string");
        taskId.put("description", "【可选】已有视频任务的 task_id：传它表示查询该任务状态，成功后自动下载；不传则新建生成任务");

        ObjectNode firstFrameId = properties.putObject("first_frame_file_asset_id");
        firstFrameId.put("type", "integer");
        firstFrameId.put("description", "【可选】首帧图片文件资产 ID（用户聊天上传的图片可从上下文 [图片引用] 的 file_asset_id 取）");

        ObjectNode firstFrameUrl = properties.putObject("first_frame_url");
        firstFrameUrl.put("type", "string");
        firstFrameUrl.put("description", "【可选】首帧图片 URL / 本地路径 / data URI");

        ObjectNode lastFrameId = properties.putObject("last_frame_file_asset_id");
        lastFrameId.put("type", "integer");
        lastFrameId.put("description", "【可选】尾帧图片文件资产 ID");

        ObjectNode lastFrameUrl = properties.putObject("last_frame_url");
        lastFrameUrl.put("type", "string");
        lastFrameUrl.put("description", "【可选】尾帧图片 URL / 本地路径 / data URI");

        ObjectNode refIds = properties.putObject("reference_image_file_asset_ids");
        refIds.put("type", "array");
        refIds.put("description", "【可选】参考图文件资产 ID 列表（多图参考，最多 50 张）");
        refIds.putObject("items").put("type", "integer");

        ObjectNode refUrls = properties.putObject("reference_image_urls");
        refUrls.put("type", "array");
        refUrls.put("description", "【可选】参考图 URL / 本地路径列表（多图参考）");
        refUrls.putObject("items").put("type", "string");

        ObjectNode resolution = properties.putObject("resolution");
        resolution.put("type", "string");
        resolution.put("enum", objectMapper.createArrayNode()
                .add("480P").add("720P").add("1080P").add("4K"));
        resolution.put("description", "【可选】分辨率，默认 720P；480P 最省 Credits，4K 最贵");

        ObjectNode ratio = properties.putObject("ratio");
        ratio.put("type", "string");
        ratio.put("enum", objectMapper.createArrayNode()
                .add("16:9").add("9:16").add("1:1").add("4:3").add("3:4").add("21:9").add("adaptive"));
        ratio.put("description", "【可选】画面比例，默认 adaptive（按素材/提示自动选择）");

        ObjectNode duration = properties.putObject("duration");
        duration.put("type", "integer");
        duration.put("description", "【可选】视频时长（秒）：-1 表示智能时长，或 2~45 的整数；不传按平台默认（智能时长）");

        ObjectNode audio = properties.putObject("audio");
        audio.put("type", "boolean");
        audio.put("description", "【可选】是否生成配音/音效（默认 true）；不需要声音时传 false");

        ObjectNode refTaskType = properties.putObject("reference_task_type");
        refTaskType.put("type", "string");
        refTaskType.put("enum", objectMapper.createArrayNode()
                .add("auto").add("reference").add("edit").add("extend"));
        refTaskType.put("description", "【可选】参考生成类型：auto（默认，文生/图生用）、reference（参考生视频）、edit（视频编辑）、extend（视频延长）");

        ObjectNode waitSeconds = properties.putObject("wait_seconds");
        waitSeconds.put("type", "integer");
        waitSeconds.put("description", "【可选】提交后最多等待生成完成的秒数（默认 240，最大 600）；超时会返回 task_id 供稍后查询");

        parameters.set("properties", properties);
        parameters.putArray("required");
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        if (mediaService == null || !mediaService.isAvailable(ToolContext.getProviderCode())) {
            return "【不支持】当前 Provider 不是阿里百炼，无法调用视频生成（video_generate 仅支持阿里百炼 / Token Plan / 千问AI平台）。"
                    + "请改用其他方式，或让用户切换到阿里百炼 Provider 后重试。";
        }
        String providerCode = ToolContext.getProviderCode();

        // 查询已有任务
        String taskId = text(arguments, "task_id");
        if (!taskId.isEmpty()) {
            return pollUntilDone(providerCode, taskId, waitSeconds(arguments), null);
        }

        String prompt = text(arguments, "prompt");
        if (prompt.isEmpty()) {
            return "【参数缺失】请提供 prompt（视频描述/指令），或传 task_id 查询已有任务。";
        }
        if (hasField(arguments, "first_frame_file_asset_id")
                && optionalLong(arguments, "first_frame_file_asset_id") == null) {
            return "【参数错误】first_frame_file_asset_id 必须是整数文件资产 ID。";
        }
        if (hasField(arguments, "last_frame_file_asset_id")
                && optionalLong(arguments, "last_frame_file_asset_id") == null) {
            return "【参数错误】last_frame_file_asset_id 必须是整数文件资产 ID。";
        }
        if (hasField(arguments, "reference_image_file_asset_ids")) {
            JsonNode arr = arguments.get("reference_image_file_asset_ids");
            if (!arr.isArray()) {
                return "【参数错误】reference_image_file_asset_ids 必须是整数数组。";
            }
            for (JsonNode node : arr) {
                if (node.isNull()) continue;
                boolean ok = node.isIntegralNumber()
                        || (node.isTextual() && node.asText("").trim().matches("\\d+"));
                if (!ok) {
                    return "【参数错误】reference_image_file_asset_ids 只能包含整数文件资产 ID。";
                }
            }
        }
        if (hasField(arguments, "duration") && optionalInt(arguments, "duration") == null) {
            return "【参数错误】duration 必须是整数（-1 或 2~45）。";
        }
        if (hasField(arguments, "wait_seconds") && optionalInt(arguments, "wait_seconds") == null) {
            return "【参数错误】wait_seconds 必须是整数（秒）。";
        }

        String resolution = text(arguments, "resolution");
        if (!resolution.isEmpty() && !List.of("480P", "720P", "1080P", "4K").contains(resolution)) {
            return "【参数错误】resolution 只能是 480P / 720P / 1080P / 4K。";
        }
        String ratio = text(arguments, "ratio");
        if (!ratio.isEmpty() && !List.of("16:9", "9:16", "1:1", "4:3", "3:4", "21:9", "adaptive").contains(ratio)) {
            return "【参数错误】ratio 只能是 16:9 / 9:16 / 1:1 / 4:3 / 3:4 / 21:9 / adaptive。";
        }
        Integer duration = optionalInt(arguments, "duration");
        if (duration != null && duration != -1 && (duration < 2 || duration > 45)) {
            return "【参数错误】duration 只能是 -1（智能时长）或 2~45 之间的整数。";
        }
        String referenceTaskType = text(arguments, "reference_task_type");
        if (!referenceTaskType.isEmpty()
                && !List.of("auto", "reference", "edit", "extend").contains(referenceTaskType)) {
            return "【参数错误】reference_task_type 只能是 auto / reference / edit / extend。";
        }

        List<MediaGenerationService.MediaRef> media;
        try {
            media = collectMedia(arguments);
        } catch (IllegalArgumentException e) {
            return "【参数错误】" + e.getMessage();
        }

        MediaGenerationService.VideoRequest request = new MediaGenerationService.VideoRequest(
                prompt,
                media.isEmpty() ? null : media,
                resolution.isEmpty() ? null : resolution,
                ratio.isEmpty() ? null : ratio,
                duration,
                optionalBoolean(arguments, "audio"),
                referenceTaskType.isEmpty() ? null : referenceTaskType
        );

        MediaGenerationService.VideoSubmitResult submitted;
        try {
            ToolContext.reportProgress("submitting", "正在提交视频生成任务…");
            submitted = mediaService.submitVideo(providerCode, request);
        } catch (RuntimeException e) {
            log.error("视频任务提交失败: provider={}", providerCode, e);
            return "【视频生成失败】视频生成任务提交失败：" + e.getMessage();
        }

        log.info("视频生成任务已提交: taskId={}, promptLen={}, mediaCount={}",
                submitted.taskId(), prompt.length(), media.size());
        return pollUntilDone(providerCode, submitted.taskId(), waitSeconds(arguments),
                buildParamSummary(resolution, ratio, duration, optionalBoolean(arguments, "audio")));
    }

    // ==================== 轮询与下载 ====================

    private String pollUntilDone(String providerCode, String taskId, int waitSeconds, String paramSummary) {
        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + waitSeconds * 1000L;
        long lastReportAt = 0L;
        String lastReportedStatus = "";
        ToolContext.reportProgress("submitted", "任务已提交，正在等待视频生成…");
        MediaGenerationService.VideoTaskResult last = null;
        while (true) {
            try {
                last = mediaService.queryVideoTask(providerCode, taskId);
            } catch (RuntimeException e) {
                log.error("查询视频任务失败: taskId={}", taskId, e);
                return "【视频任务查询失败】查询视频任务失败（task_id=" + taskId + "）：" + e.getMessage();
            }
            String status = last.status() == null ? "" : last.status();
            if (MediaGenerationService.STATUS_SUCCEEDED.equals(status)) {
                if (last.videoUrl() == null || last.videoUrl().isBlank()) {
                    return "【视频任务查询失败】视频任务已完成但未返回视频地址（task_id=" + taskId + "）";
                }
                ToolContext.reportProgress("downloading", "视频已生成，正在下载保存…");
                return saveAndFormat(taskId, last, paramSummary);
            }
            if (MediaGenerationService.STATUS_FAILED.equals(status) || MediaGenerationService.STATUS_CANCELED.equals(status)) {
                String reason = formatTaskFailure(last);
                return "【视频生成失败】视频生成" + (MediaGenerationService.STATUS_CANCELED.equals(status) ? "已被取消" : "失败")
                        + "（task_id=" + taskId + "）：" + reason;
            }
            long now = System.currentTimeMillis();
            long elapsedSec = Math.max(0L, (now - startedAt) / 1000L);
            // 阶段变化立即推，同阶段每 10 秒推一次（前端卡片显示已等待时长）
            if (!status.equals(lastReportedStatus) || now - lastReportAt >= 10_000L) {
                String phase = MediaGenerationService.STATUS_PENDING.equals(status) || status.isEmpty()
                        ? "排队中" : "生成中";
                String msg = "视频" + phase + (paramSummary == null || paramSummary.isBlank()
                        ? "" : "（" + paramSummary + "）") + " · 已等待 " + elapsedSec + " 秒…";
                ToolContext.reportProgress("running", msg);
                lastReportedStatus = status;
                lastReportAt = now;
            }
            if (now >= deadline) {
                return "【视频生成中】任务已提交，当前状态：" + (status.isEmpty() ? "PENDING" : status)
                        + "\n任务ID：" + taskId
                        + "\n说明：视频仍在生成，本次等待已到上限（" + waitSeconds + " 秒）。"
                        + "稍后再次调用 video_generate，并传入 task_id=\"" + taskId + "\" 即可查询进度并下载。"
                        + "\n计费：阿里百炼 Credits（任务完成后按次抵扣）";
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "【视频生成中】等待被中断，任务仍在后台进行（task_id=" + taskId
                        + "）。稍后传 task_id 查询即可。";
            }
        }
    }

    private String saveAndFormat(String taskId, MediaGenerationService.VideoTaskResult result, String paramSummary) {
        Path dir = MediaInputSupport.generatedDir();
        String filename = "video-" + MediaInputSupport.timestamp() + "-" + MediaInputSupport.shortId() + ".mp4";
        Path file = dir.resolve(filename);
        try {
            mediaService.downloadTo(result.videoUrl(), file);
        } catch (RuntimeException e) {
            log.error("下载生成的视频失败: taskId={}", taskId, e);
            return "【视频下载失败】视频已生成但下载失败（task_id=" + taskId + "）：" + e.getMessage()
                    + "\n临时地址（约 24 小时有效）：" + result.videoUrl();
        }

        String relPath = MediaInputSupport.displayPath(file);
        StringBuilder sb = new StringBuilder();
        sb.append("【视频生成成功】\n");
        sb.append("模型：").append(MediaGenerationService.VIDEO_MODEL).append("\n");
        sb.append("任务ID：").append(taskId).append("\n");
        sb.append("文件：").append(relPath).append("\n");
        sb.append("绝对路径：").append(file.toAbsolutePath()).append("\n");
        if (paramSummary != null && !paramSummary.isBlank()) {
            sb.append("请求参数：").append(paramSummary).append("\n");
        }
        String usageLine = formatUsage(result.usage());
        if (!usageLine.isBlank()) {
            sb.append("实际参数：").append(usageLine).append("\n");
        }
        sb.append("计费：阿里百炼 Credits（按次抵扣，非 token 结算）\n");
        sb.append("提示：视频已保存到工作区，可在生成结果卡片里直接播放。");
        log.info("视频生成完成并保存: taskId={}, file={}", taskId, relPath);
        return sb.toString();
    }

    private static String formatTaskFailure(MediaGenerationService.VideoTaskResult result) {
        String code = result.code() == null ? "" : result.code().trim();
        String message = result.message() == null ? "" : result.message().trim();
        if (!code.isEmpty() && !message.isEmpty()) {
            return code + " - " + message;
        }
        if (!message.isEmpty()) return message;
        if (!code.isEmpty()) return code;
        return "上游未返回具体原因（" + (result.rawJson() == null ? "" : abbreviate(result.rawJson(), 300)) + "）";
    }

    private static String formatUsage(Map<String, Object> usage) {
        if (usage == null || usage.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        addUsage(parts, usage, "duration", "时长", "s");
        addUsage(parts, usage, "SR", "分辨率", "P");
        addUsage(parts, usage, "fps", "帧率", "");
        addUsage(parts, usage, "ratio", "比例", "");
        addUsage(parts, usage, "dynamic_range", "动态范围", "");
        return String.join(" / ", parts);
    }

    private static void addUsage(List<String> parts, Map<String, Object> usage, String key,
                                 String label, String suffix) {
        Object value = usage.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return;
        }
        parts.add(label + " " + value + suffix);
    }

    private static String buildParamSummary(String resolution, String ratio, Integer duration, Boolean audio) {
        List<String> parts = new ArrayList<>();
        if (resolution != null && !resolution.isBlank()) parts.add(resolution);
        if (ratio != null && !ratio.isBlank()) parts.add(ratio);
        if (duration != null) parts.add(duration == -1 ? "智能时长" : duration + "s");
        if (audio != null) parts.add(audio ? "有声" : "静音");
        return String.join(" / ", parts);
    }

    // ==================== 媒体素材解析 ====================

    /**
     * 收集输入素材：首帧 / 尾帧 / 参考图；若模型未显式给素材且本轮用户只发了图，自动兜底。
     */
    private List<MediaGenerationService.MediaRef> collectMedia(JsonNode arguments) {
        List<MediaGenerationService.MediaRef> media = new ArrayList<>();
        addImage(media, "first_frame", optionalLong(arguments, "first_frame_file_asset_id"),
                textOrNull(arguments, "first_frame_url"));
        addImage(media, "last_frame", optionalLong(arguments, "last_frame_file_asset_id"),
                textOrNull(arguments, "last_frame_url"));

        for (Long id : longArray(arguments, "reference_image_file_asset_ids")) {
            String dataUri = MediaInputSupport.assetToDataUri(fileAssetService, id, ToolContext.getUserId());
            media.add(new MediaGenerationService.MediaRef("reference_image", dataUri));
        }
        for (String raw : textArray(arguments, "reference_image_urls")) {
            media.add(new MediaGenerationService.MediaRef("reference_image",
                    MediaInputSupport.resolveImageInput(raw)));
        }

        // 兜底：本轮聊天只发了 1 张图 → 作为首帧；发了多张 → 全部作为参考图
        if (media.isEmpty()) {
            List<Long> turnImages = ToolContext.getTurnImageAssetIds();
            if (turnImages != null && !turnImages.isEmpty()) {
                String type = turnImages.size() == 1 ? "first_frame" : "reference_image";
                for (Long id : turnImages) {
                    String dataUri = MediaInputSupport.assetToDataUri(fileAssetService, id, ToolContext.getUserId());
                    media.add(new MediaGenerationService.MediaRef(type, dataUri));
                }
            }
        }
        return media;
    }

    private void addImage(List<MediaGenerationService.MediaRef> media, String type, Long assetId, String raw) {
        if (assetId != null) {
            String dataUri = MediaInputSupport.assetToDataUri(fileAssetService, assetId, ToolContext.getUserId());
            media.add(new MediaGenerationService.MediaRef(type, dataUri));
            return;
        }
        if (raw != null && !raw.isBlank()) {
            media.add(new MediaGenerationService.MediaRef(type, MediaInputSupport.resolveImageInput(raw)));
        }
    }

    private int waitSeconds(JsonNode arguments) {
        Integer requested = optionalInt(arguments, "wait_seconds");
        if (requested == null) {
            return DEFAULT_WAIT_SECONDS;
        }
        if (requested < 0) {
            return 0;
        }
        return Math.min(requested, MAX_WAIT_SECONDS);
    }

    // ==================== 参数读取工具 ====================

    private static String text(JsonNode args, String field) {
        if (args == null) return "";
        return args.path(field).asText("").trim();
    }

    /** 字段存在且非 null（空字符串视为未传） */
    private static boolean hasField(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return false;
        JsonNode node = args.get(field);
        return !(node.isTextual() && node.asText("").trim().isEmpty());
    }

    private static String textOrNull(JsonNode args, String field) {
        String v = text(args, field);
        return v.isEmpty() ? null : v;
    }

    private static Boolean optionalBoolean(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return null;
        return args.path(field).asBoolean(false);
    }

    private static Integer optionalInt(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return null;
        JsonNode node = args.get(field);
        if (node.isTextual()) {
            String v = node.asText("").trim();
            if (v.isEmpty()) return null;
            try {
                return Integer.parseInt(v);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (node.isNumber()) return node.asInt();
        return null;
    }

    private static Long optionalLong(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return null;
        JsonNode node = args.get(field);
        if (node.isTextual()) {
            String v = node.asText("").trim();
            if (v.isEmpty()) return null;
            try {
                return Long.parseLong(v);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (node.isNumber()) return node.asLong();
        return null;
    }

    private static List<Long> longArray(JsonNode args, String field) {
        List<Long> out = new ArrayList<>();
        if (args == null || !args.has(field) || !args.get(field).isArray()) return out;
        for (JsonNode node : args.get(field)) {
            if (node.isNumber()) {
                out.add(node.asLong());
            } else if (node.isTextual()) {
                try {
                    String v = node.asText("").trim();
                    if (!v.isEmpty()) out.add(Long.parseLong(v));
                } catch (NumberFormatException ignore) {
                    // 非法数字跳过，由后续校验兜底
                }
            }
        }
        return out;
    }

    private static List<String> textArray(JsonNode args, String field) {
        List<String> out = new ArrayList<>();
        if (args == null || !args.has(field) || !args.get(field).isArray()) return out;
        for (JsonNode node : args.get(field)) {
            String v = node.asText("").trim();
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
