package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.BailianMediaService;
import com.example.agentdeepseek.llm.support.BailianMediaClient;
import com.example.agentdeepseek.llm.support.BailianMediaSupport;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 阿里百炼媒体生成门面实现：解析 Provider 配置后委托 {@link BailianMediaClient}。
 */
@Slf4j
@Service
public class BailianMediaServiceImpl implements BailianMediaService {

    private final LLMClientManager llmClientManager;
    private final BailianMediaClient mediaClient;

    public BailianMediaServiceImpl(LLMClientManager llmClientManager, BailianMediaClient mediaClient) {
        this.llmClientManager = llmClientManager;
        this.mediaClient = mediaClient;
    }

    @Override
    public boolean isAvailable(String providerCode) {
        return BailianMediaSupport.isAvailable(llmClientManager, providerCode);
    }

    @Override
    public ImageResult generateImage(String providerCode, ImageRequest request) {
        ProviderConfig config = requireConfig(providerCode);
        BailianMediaClient.ImageRequest clientRequest = new BailianMediaClient.ImageRequest(
                request.prompt(), request.referenceImage(), request.size(),
                request.negativePrompt(), request.promptExtend(), request.watermark(), request.seed(),
                request.n(), request.enableThinking());
        BailianMediaClient.ImageResult result = mediaClient.generateImage(config, clientRequest);
        return new ImageResult(result.requestId(), result.imageUrls(), result.usage());
    }

    @Override
    public VideoSubmitResult submitVideo(String providerCode, VideoRequest request) {
        ProviderConfig config = requireConfig(providerCode);
        List<BailianMediaClient.MediaRef> media = new ArrayList<>();
        if (request.media() != null) {
            for (MediaRef ref : request.media()) {
                if (ref != null) {
                    media.add(new BailianMediaClient.MediaRef(ref.type(), ref.url()));
                }
            }
        }
        BailianMediaClient.VideoRequest clientRequest = new BailianMediaClient.VideoRequest(
                request.prompt(), media, request.resolution(), request.ratio(),
                request.duration(), request.audio(), request.referenceTaskType());
        BailianMediaClient.VideoSubmitResult result = mediaClient.submitVideo(config, clientRequest);
        return new VideoSubmitResult(result.requestId(), result.taskId(), result.taskStatus());
    }

    @Override
    public VideoTaskResult queryVideoTask(String providerCode, String taskId) {
        ProviderConfig config = requireConfig(providerCode);
        BailianMediaClient.VideoTaskResult result = mediaClient.queryVideoTask(config, taskId);
        return new VideoTaskResult(result.requestId(), result.taskId(), result.status(), result.videoUrl(),
                result.code(), result.message(), result.usage(), result.rawJson());
    }

    @Override
    public byte[] downloadBytes(String url) {
        return mediaClient.downloadBytes(url);
    }

    @Override
    public Path downloadTo(String url, Path dest) {
        return mediaClient.downloadTo(url, dest);
    }

    private ProviderConfig requireConfig(String providerCode) {
        ProviderConfig config = BailianMediaSupport.resolveConfig(llmClientManager, providerCode);
        if (config == null) {
            throw new IllegalStateException("当前 Provider 不是阿里百炼（或未配置有效 API Key），无法调用百炼媒体生成接口");
        }
        return config;
    }
}
