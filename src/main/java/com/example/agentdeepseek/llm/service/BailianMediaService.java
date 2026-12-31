package com.example.agentdeepseek.llm.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 阿里百炼「图像 / 视频生成」能力门面（llm 域对外接口）。
 *
 * <p>内部实现见 {@code llm.service.impl.BailianMediaServiceImpl}，底层使用百炼原生
 * {@code /api/v1/...} 接口（图像同步生成、视频异步任务），仅百炼 Provider 可用。
 * 跨域调用方只能经本接口，不得直接引用 llm 域 support 实现。</p>
 */
public interface BailianMediaService {

    /** 固定图像模型：qwen-image-3.0-pro（文生图 + 图生图/编辑） */
    String IMAGE_MODEL = "qwen-image-3.0-pro";
    /** 固定视频模型：happywan（文/图/视频/音频参考 + 编辑/延长 + 有声） */
    String VIDEO_MODEL = "happywan";

    String STATUS_PENDING = "PENDING";
    String STATUS_RUNNING = "RUNNING";
    String STATUS_SUCCEEDED = "SUCCEEDED";
    String STATUS_FAILED = "FAILED";
    String STATUS_CANCELED = "CANCELED";
    String STATUS_UNKNOWN = "UNKNOWN";

    /** 当前 Provider 是否具备百炼媒体生成能力 */
    boolean isAvailable(String providerCode);

    /** 图像生成（同步）：referenceImage 为 data URI 或公网 URL */
    ImageResult generateImage(String providerCode, ImageRequest request);

    /** 视频生成：提交异步任务，立即返回 taskId */
    VideoSubmitResult submitVideo(String providerCode, VideoRequest request);

    /** 视频生成：查询任务状态（成功后返回 videoUrl；失败带 code / message） */
    VideoTaskResult queryVideoTask(String providerCode, String taskId);

    /** 下载图片结果字节 */
    byte[] downloadBytes(String url);

    /** 下载视频结果到指定文件 */
    Path downloadTo(String url, Path dest);

    /** 图像生成请求（n：输出张数 1~6；enableThinking：提示词改写时是否思考，仅 promptExtend=true 时生效） */
    record ImageRequest(String prompt, String referenceImage, String size,
                        String negativePrompt, Boolean promptExtend, Boolean watermark, Long seed,
                        Integer n, Boolean enableThinking) {
    }

    /** 图像生成结果（imageUrls 为全部结果；imageUrl() 取第一张，兼容单图调用方） */
    record ImageResult(String requestId, List<String> imageUrls, Map<String, Object> usage) {

        /** 第一张结果图（无结果时为 null） */
        public String imageUrl() {
            return imageUrls == null || imageUrls.isEmpty() ? null : imageUrls.get(0);
        }
    }

    /** 视频输入素材（type: first_frame / last_frame / reference_image / reference_video / reference_audio） */
    record MediaRef(String type, String url) {
    }

    /** 视频生成请求 */
    record VideoRequest(String prompt, List<MediaRef> media, String resolution, String ratio,
                        Integer duration, Boolean audio, String referenceTaskType) {
    }

    /** 视频任务提交结果 */
    record VideoSubmitResult(String requestId, String taskId, String taskStatus) {
    }

    /** 视频任务查询结果 */
    record VideoTaskResult(String requestId, String taskId, String status, String videoUrl,
                           String code, String message, Map<String, Object> usage, String rawJson) {
    }
}
