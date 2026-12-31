package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阿里百炼原生「图像 / 视频生成」接口客户端。
 *
 * <h3>为什么不是 OpenAI 兼容协议</h3>
 * <p>百炼的图像、视频属于扩展能力，官方文档明确<b>不在 OpenAI / Anthropic 兼容协议内</b>，
 * 必须调用原生端点：</p>
 * <ul>
 *   <li>图像（同步）：{@code POST {native}/api/v1/services/aigc/multimodal-generation/generation}</li>
 *   <li>视频（异步）：{@code POST {native}/api/v1/services/aigc/video-generation/video-synthesis}
 *       （请求头 {@code X-DashScope-Async: enable}）→ 查 {@code GET {native}/api/v1/tasks/{task_id}}</li>
 * </ul>
 * <p>{@code {native}} 由 Provider 的 baseUrl 推导（见 {@link BailianMediaSupport#resolveNativeRoot}）。</p>
 *
 * <h3>为什么用 JDK HttpClient 而不是复用的 LLM WebClient</h3>
 * <p>LLM 的 WebClient 带 429/5xx/网络错误的自动重试过滤器，这对对话请求没问题，但对
 * <b>按次计费的生成接口</b>有副作用：图像生成响应要等几十秒才回头，连接中途抖动会触发
 * 自动重试、把同一张图/同一段视频<b>重复生成并重复扣 Credits</b>。这里用不自动重试的
 * JDK HttpClient（同时承担结果下载，统一超时），提交失败明确报错而不是静默重放。</p>
 *
 * <h3>实测要点（2026-12-29）</h3>
 * <ol>
 *   <li><b>base64 data URI 可直接作为输入图片</b>：图像编辑 {@code content:[{"image":"data:image/png;base64,..."},{"text":...}]}；
 *       视频首帧 {@code input.media:[{"type":"first_frame","url":"data:image/png;base64,..."}]} 均可；</li>
 *   <li>视频参数校验是<b>异步</b>的：非法参数也会先拿到 PENDING，随后任务 FAILED，原因在查询结果的
 *       {@code output.code / output.message} —— 因此调用方必须轮询首轮并透传失败原因；</li>
 *   <li>结果 URL（图片 / 视频）均带签名、约 24 小时过期，必须生成后立即下载落盘；</li>
 *   <li>模型名固定：图像 {@code qwen-image-3.0-pro}、视频 {@code happywan}（见 {@link BailianMediaSupport}）。</li>
 * </ol>
 */
@Slf4j
@Component
public class BailianMediaClient {

    private static final String IMAGE_PATH = "/services/aigc/multimodal-generation/generation";
    private static final String VIDEO_SYNTHESIS_PATH = "/services/aigc/video-generation/video-synthesis";
    private static final String TASK_PATH = "/tasks/";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    /** 图像生成超时：单张约 1 分钟内；多图（n 最大 6）按官方建议给到 600 秒，避免等一半就断（断了已计费） */
    private static final Duration IMAGE_TIMEOUT = Duration.ofSeconds(600);
    private static final Duration VIDEO_SUBMIT_TIMEOUT = Duration.ofSeconds(90);
    private static final Duration VIDEO_QUERY_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration IMAGE_DOWNLOAD_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration VIDEO_DOWNLOAD_TIMEOUT = Duration.ofMinutes(10);

    /** 视频任务状态 */
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCEEDED = "SUCCEEDED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELED = "CANCELED";
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public BailianMediaClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    // ==================== 端点拼接（包级可见，供单测锁定） ====================

    /** 图像生成端点：resolveApiV1Base 已含 /api/v1，路径常量不得再带 /api/v1（否则 404） */
    String imageEndpoint(ProviderConfig config) {
        return BailianMediaSupport.resolveApiV1Base(config.getBaseUrl()) + IMAGE_PATH;
    }

    /** 视频提交端点（同上，路径不得重复 /api/v1） */
    String videoSynthesisEndpoint(ProviderConfig config) {
        return BailianMediaSupport.resolveApiV1Base(config.getBaseUrl()) + VIDEO_SYNTHESIS_PATH;
    }

    /** 视频任务查询端点（同上，路径不得重复 /api/v1） */
    String videoTaskEndpoint(ProviderConfig config, String taskId) {
        return BailianMediaSupport.resolveApiV1Base(config.getBaseUrl()) + TASK_PATH + taskId;
    }

    // ==================== 图像生成（同步） ====================

    /**
     * 图像生成请求（referenceImage 为 data URI 或公网 URL）。
     *
     * <p>n：输出张数 1~6（官方文档口径，不传按 1 张）；enableThinking：提示词改写时是否开启思考，
     * 仅在 promptExtend=true 时生效，不传由平台决定。</p>
     */
    public record ImageRequest(String prompt, String referenceImage, String size,
                               String negativePrompt, Boolean promptExtend, Boolean watermark, Long seed,
                               Integer n, Boolean enableThinking) {
    }

    /** 图像生成结果（imageUrls 为全部结果，n>1 时多张；imageUrl() 取第一张，兼容单图调用方） */
    public record ImageResult(String requestId, List<String> imageUrls, Map<String, Object> usage) {

        /** 第一张结果图（无结果时为 null） */
        public String imageUrl() {
            return imageUrls == null || imageUrls.isEmpty() ? null : imageUrls.get(0);
        }
    }

    /** 调用百炼图像生成（文生图 / 图生图编辑） */
    public ImageResult generateImage(ProviderConfig config, ImageRequest request) {
        String endpoint = imageEndpoint(config);
        ObjectNode body = buildImageBody(request);
        String json = post(config, endpoint, body, IMAGE_TIMEOUT, null);
        ImageResult result = parseImageResponse(json);
        if (result.imageUrl() == null || result.imageUrl().isBlank()) {
            throw new RuntimeException("百炼图像生成响应缺少图片地址: " + abbreviate(json, 300));
        }
        log.info("百炼图像生成完成: model={}, requestId={}, usage={}",
                BailianMediaSupport.IMAGE_MODEL, result.requestId(), result.usage());
        return result;
    }

    /** 构造图像生成请求体（包级可见，便于单测） */
    ObjectNode buildImageBody(ImageRequest request) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", BailianMediaSupport.IMAGE_MODEL);
        ObjectNode input = body.putObject("input");
        ArrayNode messages = input.putArray("messages");
        ObjectNode message = messages.addObject();
        message.put("role", "user");
        ArrayNode content = message.putArray("content");
        if (request.referenceImage() != null && !request.referenceImage().isBlank()) {
            ObjectNode image = content.addObject();
            image.put("image", request.referenceImage());
        }
        ObjectNode text = content.addObject();
        text.put("text", request.prompt());
        ObjectNode params = objectMapper.createObjectNode();
        boolean hasParams = false;
        if (notBlank(request.size())) { params.put("size", request.size().trim()); hasParams = true; }
        if (notBlank(request.negativePrompt())) { params.put("negative_prompt", request.negativePrompt()); hasParams = true; }
        if (request.promptExtend() != null) { params.put("prompt_extend", request.promptExtend()); hasParams = true; }
        if (request.watermark() != null) { params.put("watermark", request.watermark()); hasParams = true; }
        if (request.seed() != null) { params.put("seed", request.seed()); hasParams = true; }
        if (request.n() != null) { params.put("n", request.n()); hasParams = true; }
        if (request.enableThinking() != null) { params.put("enable_thinking", request.enableThinking()); hasParams = true; }
        if (hasParams) {
            body.set("parameters", params);
        }
        return body;
    }

    ImageResult parseImageResponse(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            String requestId = root.path("request_id").asText("");
            List<String> imageUrls = new ArrayList<>();
            JsonNode content = root.path("output").path("choices").path(0).path("message").path("content");
            if (content.isArray()) {
                for (JsonNode item : content) {
                    String image = item.path("image").asText("");
                    if (!image.isBlank()) {
                        imageUrls.add(image);
                    }
                }
            }
            Map<String, Object> usage = toMap(root.path("usage"));
            return new ImageResult(requestId, imageUrls, usage);
        } catch (Exception e) {
            throw new RuntimeException("解析百炼图像生成响应失败: " + e.getMessage(), e);
        }
    }

    // ==================== 视频生成（异步任务） ====================

    /** 视频输入素材（type: first_frame / last_frame / reference_image / reference_video / reference_audio） */
    public record MediaRef(String type, String url) {
    }

    /** 视频生成请求 */
    public record VideoRequest(String prompt, List<MediaRef> media, String resolution, String ratio,
                               Integer duration, Boolean audio, String referenceTaskType) {
    }

    /** 视频任务提交结果 */
    public record VideoSubmitResult(String requestId, String taskId, String taskStatus) {
    }

    /** 视频任务查询结果 */
    public record VideoTaskResult(String requestId, String taskId, String status, String videoUrl,
                                  String code, String message, Map<String, Object> usage, String rawJson) {
    }

    /** 提交视频生成任务（异步，立即返回 taskId） */
    public VideoSubmitResult submitVideo(ProviderConfig config, VideoRequest request) {
        String endpoint = videoSynthesisEndpoint(config);
        ObjectNode body = buildVideoBody(request);
        String json = post(config, endpoint, body, VIDEO_SUBMIT_TIMEOUT, Map.of("X-DashScope-Async", "enable"));
        try {
            JsonNode root = objectMapper.readTree(json);
            String requestId = root.path("request_id").asText("");
            JsonNode output = root.path("output");
            String taskId = output.path("task_id").asText("");
            String status = output.path("task_status").asText("");
            if (taskId.isBlank()) {
                throw new RuntimeException("百炼视频任务提交响应缺少 task_id: " + abbreviate(json, 300));
            }
            log.info("百炼视频任务已提交: model={}, taskId={}, status={}",
                    BailianMediaSupport.VIDEO_MODEL, taskId, status);
            return new VideoSubmitResult(requestId, taskId, status);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("解析百炼视频提交响应失败: " + e.getMessage(), e);
        }
    }

    /** 查询视频任务状态 */
    public VideoTaskResult queryVideoTask(ProviderConfig config, String taskId) {
        String endpoint = videoTaskEndpoint(config, taskId);
        String json = get(config, endpoint, VIDEO_QUERY_TIMEOUT);
        return parseVideoTaskResponse(json, taskId);
    }

    /** 构造视频生成请求体（包级可见，便于单测） */
    ObjectNode buildVideoBody(VideoRequest request) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", BailianMediaSupport.VIDEO_MODEL);
        ObjectNode input = body.putObject("input");
        input.put("prompt", request.prompt());
        if (request.media() != null && !request.media().isEmpty()) {
            ArrayNode media = input.putArray("media");
            for (MediaRef ref : request.media()) {
                if (ref == null || !notBlank(ref.url())) {
                    continue;
                }
                ObjectNode item = media.addObject();
                item.put("type", ref.type());
                item.put("url", ref.url());
            }
        }
        ObjectNode params = objectMapper.createObjectNode();
        boolean hasParams = false;
        if (notBlank(request.resolution())) { params.put("resolution", request.resolution()); hasParams = true; }
        if (notBlank(request.ratio())) { params.put("ratio", request.ratio()); hasParams = true; }
        if (request.duration() != null) { params.put("duration", request.duration()); hasParams = true; }
        if (request.audio() != null) { params.put("audio", request.audio()); hasParams = true; }
        if (notBlank(request.referenceTaskType())) {
            params.put("reference_task_type", request.referenceTaskType());
            hasParams = true;
        }
        if (hasParams) {
            body.set("parameters", params);
        }
        return body;
    }

    VideoTaskResult parseVideoTaskResponse(String json, String fallbackTaskId) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode output = root.path("output");
            String taskId = output.path("task_id").asText(fallbackTaskId);
            String status = output.path("task_status").asText("");
            String videoUrl = output.path("video_url").asText("");
            String code = output.path("code").asText(root.path("code").asText(""));
            String message = output.path("message").asText(root.path("message").asText(""));
            Map<String, Object> usage = toMap(root.path("usage"));
            return new VideoTaskResult(root.path("request_id").asText(""), taskId, status,
                    videoUrl, code, message, usage, json);
        } catch (Exception e) {
            throw new RuntimeException("解析百炼视频任务响应失败: " + e.getMessage(), e);
        }
    }

    // ==================== 下载 ====================

    /** 下载图片为字节（结果 URL 约 24h 过期，需立即下载） */
    public byte[] downloadBytes(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(IMAGE_DOWNLOAD_TIMEOUT)
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                if (response.statusCode() / 100 != 2) {
                    throw new IOException("HTTP " + response.statusCode());
                }
                return in.readAllBytes();
            }
        } catch (Exception e) {
            throw new RuntimeException("下载生成结果失败: " + e.getMessage(), e);
        }
    }

    /** 下载视频流式落盘 */
    public Path downloadTo(String url, Path dest) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(VIDEO_DOWNLOAD_TIMEOUT)
                .GET()
                .build();
        try {
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                if (response.statusCode() / 100 != 2) {
                    throw new IOException("HTTP " + response.statusCode());
                }
                if (dest.getParent() != null) {
                    Files.createDirectories(dest.getParent());
                }
                Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
                return dest;
            }
        } catch (Exception e) {
            throw new RuntimeException("下载生成的视频失败: " + e.getMessage(), e);
        }
    }

    // ==================== 内部 HTTP（不自动重试：避免付费生成被重复提交） ====================

    private String post(ProviderConfig config, String endpoint, ObjectNode body, Duration timeout,
                        Map<String, String> extraHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(timeout)
                .header("Authorization", "Bearer " + config.getApiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
        return send(builder.build(), endpoint);
    }

    private String get(ProviderConfig config, String endpoint, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(timeout)
                .header("Authorization", "Bearer " + config.getApiKey())
                .GET()
                .build();
        return send(request, endpoint);
    }

    private String send(HttpRequest request, String endpoint) {
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            String body = response.body() == null ? "" : response.body();
            if (status / 100 != 2) {
                String detail = parseErrorMessage(body);
                throw new RuntimeException("HTTP " + status + (detail.isBlank() ? "" : " " + detail));
            }
            if (body.isBlank()) {
                throw new RuntimeException("返回空响应（" + endpoint + "）");
            }
            return body;
        } catch (RuntimeException e) {
            throw new RuntimeException("调用百炼媒体接口失败(" + endpoint + "): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("调用百炼媒体接口被中断(" + endpoint + ")", e);
        } catch (Exception e) {
            throw new RuntimeException("调用百炼媒体接口失败(" + endpoint + "): " + e.getMessage(), e);
        }
    }

    /** 从百炼错误 JSON 体提取可读原因 */
    String parseErrorMessage(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            String message = root.path("message").asText("");
            if (message.isBlank()) {
                message = root.path("error").path("message").asText("");
            }
            String code = root.path("code").asText(root.path("error").path("code").asText(""));
            if (!code.isBlank() && !message.isBlank()) {
                return code + ": " + message;
            }
            return message.isBlank() ? code : message;
        } catch (Exception ignore) {
            return abbreviate(body, 300);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> map = objectMapper.convertValue(node, LinkedHashMap.class);
            return map == null ? new LinkedHashMap<>() : map;
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
