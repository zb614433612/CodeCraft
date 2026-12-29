package com.example.agentdeepseek.asset.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 媒体生成对外门面（asset 域，供 tool 域调用）。
 *
 * <p><b>为什么在 asset 域再包一层</b>：模块依赖矩阵里 tool 域不能直接依赖 llm 域，
 * 但 tool 域允许依赖 asset 域；asset 域又是允许依赖 llm 域的。本接口把 llm 域的
 * 百炼媒体生成能力以「资产产出」的形态暴露给工具层（生成的图片本身就是文件资产），
 * 工具只需依赖本接口即可，不需要也不允许直接引用 llm 域类型。</p>
 */
public interface MediaGenerationService {

    String IMAGE_MODEL = "qwen-image-3.0-pro";
    String VIDEO_MODEL = "happywan";

    String STATUS_PENDING = "PENDING";
    String STATUS_RUNNING = "RUNNING";
    String STATUS_SUCCEEDED = "SUCCEEDED";
    String STATUS_FAILED = "FAILED";
    String STATUS_CANCELED = "CANCELED";
    String STATUS_UNKNOWN = "UNKNOWN";

    /** 当前 Provider 是否具备百炼媒体生成能力 */
    boolean isAvailable(String providerCode);

    /** 图像生成（同步） */
    ImageResult generateImage(String providerCode, ImageRequest request);

    /** 视频生成：提交异步任务 */
    VideoSubmitResult submitVideo(String providerCode, VideoRequest request);

    /** 视频生成：查询任务 */
    VideoTaskResult queryVideoTask(String providerCode, String taskId);

    /** 下载图片字节 */
    byte[] downloadBytes(String url);

    /** 下载视频到文件 */
    Path downloadTo(String url, Path dest);

    record ImageRequest(String prompt, String referenceImage, String size,
                        String negativePrompt, Boolean promptExtend, Boolean watermark, Long seed) {
    }

    record ImageResult(String requestId, String imageUrl, Map<String, Object> usage) {
    }

    record MediaRef(String type, String url) {
    }

    record VideoRequest(String prompt, List<MediaRef> media, String resolution, String ratio,
                        Integer duration, Boolean audio, String referenceTaskType) {
    }

    record VideoSubmitResult(String requestId, String taskId, String taskStatus) {
    }

    record VideoTaskResult(String requestId, String taskId, String status, String videoUrl,
                           String code, String message, Map<String, Object> usage, String rawJson) {
    }
}
