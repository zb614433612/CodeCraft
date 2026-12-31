package com.example.agentdeepseek.asset.service.impl;

import com.example.agentdeepseek.asset.service.MediaGenerationService;
import com.example.agentdeepseek.llm.service.BailianMediaService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 媒体生成门面实现：适配 asset 域 DTO 与 llm 域 {@link BailianMediaService}。
 */
@Slf4j
@Service
public class MediaGenerationServiceImpl implements MediaGenerationService {

    private final BailianMediaService bailianMediaService;

    public MediaGenerationServiceImpl(BailianMediaService bailianMediaService) {
        this.bailianMediaService = bailianMediaService;
    }

    @Override
    public boolean isAvailable(String providerCode) {
        return bailianMediaService.isAvailable(providerCode);
    }

    @Override
    public ImageResult generateImage(String providerCode, ImageRequest request) {
        BailianMediaService.ImageRequest llmRequest = new BailianMediaService.ImageRequest(
                request.prompt(), request.referenceImage(), request.size(),
                request.negativePrompt(), request.promptExtend(), request.watermark(), request.seed(),
                request.n(), request.enableThinking());
        BailianMediaService.ImageResult result = bailianMediaService.generateImage(providerCode, llmRequest);
        return new ImageResult(result.requestId(), result.imageUrls(), result.usage());
    }

    @Override
    public VideoSubmitResult submitVideo(String providerCode, VideoRequest request) {
        List<BailianMediaService.MediaRef> media = new ArrayList<>();
        if (request.media() != null) {
            for (MediaRef ref : request.media()) {
                if (ref != null) {
                    media.add(new BailianMediaService.MediaRef(ref.type(), ref.url()));
                }
            }
        }
        BailianMediaService.VideoRequest llmRequest = new BailianMediaService.VideoRequest(
                request.prompt(), media, request.resolution(), request.ratio(),
                request.duration(), request.audio(), request.referenceTaskType());
        BailianMediaService.VideoSubmitResult result = bailianMediaService.submitVideo(providerCode, llmRequest);
        return new VideoSubmitResult(result.requestId(), result.taskId(), result.taskStatus());
    }

    @Override
    public VideoTaskResult queryVideoTask(String providerCode, String taskId) {
        BailianMediaService.VideoTaskResult result = bailianMediaService.queryVideoTask(providerCode, taskId);
        return new VideoTaskResult(result.requestId(), result.taskId(), result.status(), result.videoUrl(),
                result.code(), result.message(), result.usage(), result.rawJson());
    }

    @Override
    public byte[] downloadBytes(String url) {
        return bailianMediaService.downloadBytes(url);
    }

    @Override
    public Path downloadTo(String url, Path dest) {
        return bailianMediaService.downloadTo(url, dest);
    }
}
