package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.asset.service.MediaGenerationService;
import com.example.agentdeepseek.tool.service.impl.ToolDetailServiceImpl;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 媒体生成工具（image_generate / video_generate）测试：
 * schema 暴露模型参数、非百炼拒绝、参数校验、以及用 stub 门面跑通成功/等待/失败输出。
 */
class MediaGenerateToolsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static final byte[] TINY_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    /** 可变行为的 MediaGenerationService stub（不碰网络） */
    private static final class StubMediaService implements MediaGenerationService {
        boolean available = true;
        List<String> imageUrls = List.of("https://example.com/a.png");
        String videoStatus = "SUCCEEDED";
        String videoUrl = "https://example.com/v.mp4";
        String failCode = "";
        String failMessage = "";
        ImageRequest lastImageRequest;
        VideoRequest lastVideoRequest;

        @Override
        public boolean isAvailable(String providerCode) {
            return available;
        }

        @Override
        public ImageResult generateImage(String providerCode, ImageRequest request) {
            lastImageRequest = request;
            return new ImageResult("req-1", imageUrls, Map.of("output_width", 1024, "output_height", 1024));
        }

        @Override
        public VideoSubmitResult submitVideo(String providerCode, VideoRequest request) {
            lastVideoRequest = request;
            return new VideoSubmitResult("req-v", "task-1", "PENDING");
        }

        @Override
        public VideoTaskResult queryVideoTask(String providerCode, String taskId) {
            return new VideoTaskResult("req-q", taskId, videoStatus, videoUrl, failCode, failMessage, Map.of(), "{}");
        }

        @Override
        public byte[] downloadBytes(String url) {
            return TINY_PNG;
        }

        @Override
        public Path downloadTo(String url, Path dest) {
            try {
                Files.createDirectories(dest.getParent());
                Files.write(dest, new byte[]{1, 2, 3});
                return dest;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    @AfterEach
    void cleanupContext() {
        ToolContext.clear();
        ProjectRootContext.clear();
    }

    @Test
    void imageToolExposesOptionalSizeParameters() {
        ImageGenerateTool tool = new ImageGenerateTool(mapper, null, null);
        assertEquals("image_generate", tool.getName());
        JsonNode params = tool.getParameters();
        JsonNode props = params.path("properties");
        assertTrue(props.has("prompt"));
        assertTrue(props.has("ref_image_file_asset_id"));
        assertTrue(props.has("ref_image"));
        assertTrue(props.has("size"));
        assertTrue(props.has("negative_prompt"));
        assertTrue(props.has("prompt_extend"));
        assertTrue(props.has("watermark"));
        assertTrue(props.has("seed"));
        assertTrue(props.has("n"));
        assertTrue(props.has("enable_thinking"));
        assertTrue(props.path("size").path("description").asText().contains("512*512~2048*2048"));
        assertEquals("prompt", params.path("required").path(0).asText());
        assertTrue(tool.getDescription().contains("Credits"));
    }

    @Test
    void videoToolExposesResolutionRatioDurationAndImageInputs() {
        VideoGenerateTool tool = new VideoGenerateTool(mapper, null, null);
        assertEquals("video_generate", tool.getName());
        JsonNode props = tool.getParameters().path("properties");
        assertTrue(props.has("prompt"));
        assertTrue(props.has("task_id"));
        assertTrue(props.has("first_frame_file_asset_id"));
        assertTrue(props.has("first_frame_url"));
        assertTrue(props.has("last_frame_file_asset_id"));
        assertTrue(props.has("reference_image_file_asset_ids"));
        assertTrue(props.has("resolution"));
        assertTrue(props.has("ratio"));
        assertTrue(props.has("duration"));
        assertTrue(props.has("audio"));
        assertTrue(props.has("reference_task_type"));
        assertTrue(props.has("wait_seconds"));
        assertEquals(4, props.path("resolution").path("enum").size());
        assertEquals(7, props.path("ratio").path("enum").size());
        assertTrue(tool.getDescription().contains("Credits"));
    }

    @Test
    void bothToolsRejectWhenProviderNotBailian() {
        // providerCode 为空 + manager=null → 判定为非百炼，两个工具都应在执行级兜底拒绝且不 NPE
        ToolContext.setProviderCode(null);
        ImageGenerateTool imageTool = new ImageGenerateTool(mapper, null, null);
        String imgResult = imageTool.execute(mapper.createObjectNode().put("prompt", "一只猫"));
        assertTrue(imgResult.startsWith("【不支持】"), imgResult);

        VideoGenerateTool videoTool = new VideoGenerateTool(mapper, null, null);
        String vidResult = videoTool.execute(mapper.createObjectNode().put("prompt", "一段视频"));
        assertTrue(vidResult.startsWith("【不支持】"), vidResult);
    }

    @Test
    void turnImageAssetIdsContextRoundTripAndClear() {
        ToolContext.setTurnImageAssetIds(List.of(11L, 22L));
        assertEquals(List.of(11L, 22L), ToolContext.getTurnImageAssetIds());
        ToolContext.setTurnImageAssetIds(null);
        assertTrue(ToolContext.getTurnImageAssetIds().isEmpty());
        ToolContext.setTurnImageAssetIds(List.of(33L));
        ToolContext.clear();
        assertTrue(ToolContext.getTurnImageAssetIds().isEmpty());
    }

    @Test
    void detailMetaMarksCreditsBillingAndQueryMode() {
        ToolDetailServiceImpl detailService = new ToolDetailServiceImpl(null);
        Map<String, Object> imageMeta = detailService.generateMeta("image_generate",
                mapper.createObjectNode().put("prompt", "一只猫"));
        assertNotNull(imageMeta);
        assertEquals("generate", imageMeta.get("action"));
        assertTrue(String.valueOf(imageMeta.get("summary")).contains("Credits"));

        Map<String, Object> queryMeta = detailService.generateMeta("video_generate",
                mapper.createObjectNode().put("task_id", "task-1"));
        assertNotNull(queryMeta);
        assertEquals("query", queryMeta.get("action"));
        assertEquals("task-1", queryMeta.get("target"));
    }

    @Test
    void imageGenerateSuccessSavesFileAndMarksCredits(@TempDir Path tempDir) throws Exception {
        ProjectRootContext.set(tempDir.toString());
        ToolContext.setProviderCode("bailian");
        StubMediaService stub = new StubMediaService();
        ImageGenerateTool tool = new ImageGenerateTool(mapper, stub, null);

        var args = mapper.createObjectNode()
                .put("prompt", "一只猫")
                .put("size", "1024*1024")
                .put("negative_prompt", "模糊")
                .put("prompt_extend", false)
                .put("watermark", true)
                .put("seed", 42);
        String result = tool.execute(args);

        assertTrue(result.startsWith("【图像生成成功】"), result);
        assertTrue(result.contains("Credits"), result);
        assertTrue(result.contains("尺寸：1024×1024"), result);
        assertTrue(result.contains("文件：.codecraft/generated-media/image-"), result);
        assertNotNull(stub.lastImageRequest);
        assertEquals("1024*1024", stub.lastImageRequest.size());
        assertEquals("模糊", stub.lastImageRequest.negativePrompt());
        assertEquals(false, stub.lastImageRequest.promptExtend());
        assertEquals(true, stub.lastImageRequest.watermark());
        assertEquals(42L, stub.lastImageRequest.seed());
        Path saved = tempDir.resolve(".codecraft").resolve("generated-media");
        try (var stream = Files.list(saved)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().endsWith(".png")));
        }
    }

    @Test
    void imageToolSavesAllImagesWhenNRequested(@TempDir Path tempDir) throws Exception {
        ProjectRootContext.set(tempDir.toString());
        ToolContext.setProviderCode("bailian");
        StubMediaService stub = new StubMediaService();
        stub.imageUrls = List.of("https://example.com/a.png", "https://example.com/b.png");
        ImageGenerateTool tool = new ImageGenerateTool(mapper, stub, null);

        String result = tool.execute(mapper.createObjectNode()
                .put("prompt", "两只猫").put("n", 2).put("enable_thinking", true));

        assertTrue(result.startsWith("【图像生成成功】"), result);
        assertTrue(result.contains("数量：2 张"), result);
        // 首张必须是行首「键：值」（前端卡片按 ^键： 解析且只扫前 16 行，带编号前缀会取不到图）
        assertTrue(result.contains("\n文件：.codecraft/generated-media/image-"), result);
        assertTrue(result.contains("其余图片："), result);
        assertTrue(result.contains("[2] 文件："), result);
        assertFalse(result.contains("[1] 文件："), "首张不应带编号前缀（会破坏前端键值解析）");
        assertEquals(2, stub.lastImageRequest.n());
        assertEquals(Boolean.TRUE, stub.lastImageRequest.enableThinking());
        Path savedDir = tempDir.resolve(".codecraft").resolve("generated-media");
        try (var stream = Files.list(savedDir)) {
            assertEquals(2, stream.filter(p -> p.getFileName().toString().endsWith(".png")).count());
        }
    }

    @Test
    void imageToolRejectsOutOfRangeN() {
        ToolContext.setProviderCode("bailian");
        StubMediaService stub = new StubMediaService();
        ImageGenerateTool tool = new ImageGenerateTool(mapper, stub, null);
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("n", 0))
                .startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("n", 7))
                .startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("n", "abc"))
                .startsWith("【参数错误】"));
        assertNull(stub.lastImageRequest, "参数非法时不应发起生成请求");
    }

    @Test
    void imageToolRejectsSizeOutOfOfficialRange() {
        ToolContext.setProviderCode("bailian");
        StubMediaService stub = new StubMediaService();
        ImageGenerateTool tool = new ImageGenerateTool(mapper, stub, null);
        // 面积过小 / 面积过大 / 宽高比超过 8:1 都应在本地被拦下
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("size", "256*256"))
                .startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("size", "4096*4096"))
                .startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("size", "4096*256"))
                .startsWith("【参数错误】"));
        // 极大数：单边上限拦截（先卡单边再乘，防 long 溢出绕开面积校验）
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("size", "999999999*999999999"))
                .startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode().put("prompt", "猫").put("size", "16777217*16777217"))
                .startsWith("【参数错误】"));
        assertNull(stub.lastImageRequest);
    }

    @Test
    void imageToolRejectsInvalidNumericArgument() {
        ToolContext.setProviderCode("bailian");
        ImageGenerateTool tool = new ImageGenerateTool(mapper, new StubMediaService(), null);
        String result = tool.execute(mapper.createObjectNode()
                .put("prompt", "猫")
                .put("ref_image_file_asset_id", "abc"));
        assertTrue(result.startsWith("【参数错误】"), result);
    }

    @Test
    void videoGenerateSuccessSavesFileAndMarksCredits(@TempDir Path tempDir) throws Exception {
        ProjectRootContext.set(tempDir.toString());
        ToolContext.setProviderCode("bailian");
        StubMediaService stub = new StubMediaService();
        VideoGenerateTool tool = new VideoGenerateTool(mapper, stub, null);

        var args = mapper.createObjectNode()
                .put("prompt", "画面轻微发光")
                .put("resolution", "480P")
                .put("ratio", "adaptive")
                .put("duration", 2)
                .put("audio", false)
                .put("wait_seconds", 0);
        String result = tool.execute(args);

        assertTrue(result.startsWith("【视频生成成功】"), result);
        assertTrue(result.contains("Credits"), result);
        assertTrue(result.contains("任务ID：task-1"), result);
        assertNotNull(stub.lastVideoRequest);
        assertEquals("480P", stub.lastVideoRequest.resolution());
        assertEquals(2, stub.lastVideoRequest.duration());
        assertEquals(false, stub.lastVideoRequest.audio());
        Path saved = tempDir.resolve(".codecraft").resolve("generated-media");
        try (var stream = Files.list(saved)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().endsWith(".mp4")));
        }
    }

    @Test
    void videoToolReturnsTaskIdWhenStillRunningAndFailureMessageWhenFailed() {
        ToolContext.setProviderCode("bailian");

        StubMediaService running = new StubMediaService();
        running.videoStatus = "RUNNING";
        VideoGenerateTool tool = new VideoGenerateTool(mapper, running, null);
        String pending = tool.execute(mapper.createObjectNode()
                .put("prompt", "测试").put("wait_seconds", 0));
        assertTrue(pending.startsWith("【视频生成中】"), pending);
        assertTrue(pending.contains("task-1"), pending);

        StubMediaService failed = new StubMediaService();
        failed.videoStatus = "FAILED";
        failed.failCode = "InvalidParameter";
        failed.failMessage = "duration must be -1 or an integer from 2 to 45";
        VideoGenerateTool tool2 = new VideoGenerateTool(mapper, failed, null);
        String failResult = tool2.execute(mapper.createObjectNode()
                .put("prompt", "测试").put("wait_seconds", 0));
        assertTrue(failResult.startsWith("【视频生成失败】"), failResult);
        assertTrue(failResult.contains("duration must be"), failResult);
    }

    @Test
    void videoToolRejectsInvalidParamsBeforeCallingService() {
        ToolContext.setProviderCode("bailian");
        VideoGenerateTool tool = new VideoGenerateTool(mapper, new StubMediaService(), null);
        assertTrue(tool.execute(mapper.createObjectNode()
                .put("prompt", "x").put("duration", "abc")).startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode()
                .put("prompt", "x").put("resolution", "999P")).startsWith("【参数错误】"));
        assertTrue(tool.execute(mapper.createObjectNode()
                .put("prompt", "x").put("duration", 60)).startsWith("【参数错误】"));
    }

    @Test
    void toolsReportProgressWithCurrentToolContext(@TempDir Path tempDir) {
        ProjectRootContext.set(tempDir.toString());
        ToolContext.setProviderCode("bailian");

        // 图像：生成前与保存前各推一次进度
        List<String> imageEvents = new ArrayList<>();
        ToolContext.setCurrentTool("call-img", "image_generate");
        ToolContext.setProgressListener((stage, message) -> imageEvents.add(stage + ":" + message));
        String imageResult = new ImageGenerateTool(mapper, new StubMediaService(), null)
                .execute(mapper.createObjectNode().put("prompt", "一只猫"));
        assertTrue(imageResult.startsWith("【图像生成成功】"), imageResult);
        assertTrue(imageEvents.stream().anyMatch(e -> e.startsWith("generating:")), imageEvents.toString());
        assertTrue(imageEvents.stream().anyMatch(e -> e.startsWith("downloading:")), imageEvents.toString());
        ToolContext.clearCurrentTool();
        assertNull(ToolContext.getCurrentToolCallId());

        // 视频：提交 + 轮询 + 下载各推一次进度（stub 直接成功，wait_seconds=0）
        List<String> videoEvents = new ArrayList<>();
        ToolContext.setCurrentTool("call-vid", "video_generate");
        ToolContext.setProgressListener((stage, message) -> videoEvents.add(stage + ":" + message));
        String videoResult = new VideoGenerateTool(mapper, new StubMediaService(), null)
                .execute(mapper.createObjectNode()
                        .put("prompt", "一段视频").put("resolution", "480P").put("duration", 2).put("wait_seconds", 0));
        assertTrue(videoResult.startsWith("【视频生成成功】"), videoResult);
        assertTrue(videoEvents.stream().anyMatch(e -> e.startsWith("submitting:")), videoEvents.toString());
        assertTrue(videoEvents.stream().anyMatch(e -> e.startsWith("submitted:")), videoEvents.toString());
        assertTrue(videoEvents.stream().anyMatch(e -> e.startsWith("downloading:")), videoEvents.toString());
        assertEquals("call-vid", ToolContext.getCurrentToolCallId());
        assertEquals("video_generate", ToolContext.getCurrentToolName());

        // 无监听器时上报是空操作（不抛错）
        ToolContext.setProgressListener(null);
        ToolContext.reportProgress("x", "y");
    }
}
