package com.example.agentdeepseek.asset.service.impl;

import com.example.agentdeepseek.asset.service.MediaGenerationService;
import com.example.agentdeepseek.llm.service.BailianMediaService;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * asset 域媒体生成门面适配测试（stub 掉 llm 门面，不依赖网络）。
 */
class MediaGenerationServiceImplTest {

    private static final class StubLlmMediaService implements BailianMediaService {
        String lastProviderCode;
        ImageRequest lastImageRequest;
        VideoRequest lastVideoRequest;

        @Override
        public boolean isAvailable(String providerCode) {
            return "bailian".equals(providerCode);
        }

        @Override
        public ImageResult generateImage(String providerCode, ImageRequest request) {
            lastProviderCode = providerCode;
            lastImageRequest = request;
            return new ImageResult("req-img", List.of("https://example.com/a.png"), Map.of("output_width", 1024));
        }

        @Override
        public VideoSubmitResult submitVideo(String providerCode, VideoRequest request) {
            lastProviderCode = providerCode;
            lastVideoRequest = request;
            return new VideoSubmitResult("req-v", "task-1", "PENDING");
        }

        @Override
        public VideoTaskResult queryVideoTask(String providerCode, String taskId) {
            lastProviderCode = providerCode;
            return new VideoTaskResult("req-q", taskId, "SUCCEEDED", "https://example.com/v.mp4",
                    "", "", Map.of("duration", 2.0), "{}");
        }

        @Override
        public byte[] downloadBytes(String url) {
            return new byte[]{1, 2, 3};
        }

        @Override
        public Path downloadTo(String url, Path dest) {
            return dest;
        }
    }

    @Test
    void adaptsImageAndVideoRequestsToLlmFacade() {
        StubLlmMediaService stub = new StubLlmMediaService();
        MediaGenerationServiceImpl service = new MediaGenerationServiceImpl(stub);

        assertTrue(service.isAvailable("bailian"));
        assertFalse(service.isAvailable("deepseek"));

        MediaGenerationService.ImageResult image = service.generateImage("bailian",
                new MediaGenerationService.ImageRequest("猫", "data:image/png;base64,AAA",
                        "1024*1024", "模糊", false, true, 7L, 2, true));
        assertEquals("req-img", image.requestId());
        assertEquals("https://example.com/a.png", image.imageUrl());
        assertEquals("bailian", stub.lastProviderCode);
        assertEquals("data:image/png;base64,AAA", stub.lastImageRequest.referenceImage());
        assertEquals("1024*1024", stub.lastImageRequest.size());
        assertEquals(2, stub.lastImageRequest.n());
        assertEquals(true, stub.lastImageRequest.enableThinking());

        MediaGenerationService.VideoSubmitResult submit = service.submitVideo("bailian",
                new MediaGenerationService.VideoRequest("发光", List.of(
                        new MediaGenerationService.MediaRef("first_frame", "data:image/png;base64,BBB")),
                        "480P", "adaptive", 2, false, "auto"));
        assertEquals("task-1", submit.taskId());
        assertEquals(List.of("first_frame"), stub.lastVideoRequest.media().stream()
                .map(BailianMediaService.MediaRef::type).toList());

        MediaGenerationService.VideoTaskResult task = service.queryVideoTask("bailian", "task-1");
        assertEquals("SUCCEEDED", task.status());
        assertEquals("https://example.com/v.mp4", task.videoUrl());

        assertArrayEquals(new byte[]{1, 2, 3}, service.downloadBytes("https://example.com/a.png"));
        assertEquals(Path.of("x.mp4"), service.downloadTo("https://example.com/v.mp4", Path.of("x.mp4")));
    }
}
