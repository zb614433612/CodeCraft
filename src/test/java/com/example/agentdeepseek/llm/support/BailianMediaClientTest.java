package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 百炼媒体客户端请求体构造与响应解析测试（不依赖真实网络）。
 */
class BailianMediaClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final BailianMediaClient client = new BailianMediaClient(mapper);

    @Test
    void endpointsContainApiV1ExactlyOnceForAllBaseUrlShapes() {
        String[][] cases = {
                {"https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1", "https://token-plan.maas.qianwenaiapi.com"},
                {"https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1/", "https://token-plan.maas.qianwenaiapi.com"},
                {"https://dashscope.aliyuncs.com/api/v1", "https://dashscope.aliyuncs.com"},
                {"https://dashscope.aliyuncs.com/v1", "https://dashscope.aliyuncs.com"},
                {"https://dashscope.aliyuncs.com", "https://dashscope.aliyuncs.com"}
        };
        for (String[] item : cases) {
            String baseUrl = item[0];
            String root = item[1];
            ProviderConfig config = new ProviderConfig();
            config.setBaseUrl(baseUrl);
            String image = client.imageEndpoint(config);
            String video = client.videoSynthesisEndpoint(config);
            String task = client.videoTaskEndpoint(config, "task-1");
            assertEquals(1, countOccurrences(image, "/api/v1"), "图像端点不应重复 /api/v1: " + image);
            assertEquals(1, countOccurrences(video, "/api/v1"), "视频端点不应重复 /api/v1: " + video);
            assertEquals(1, countOccurrences(task, "/api/v1"), "任务端点不应重复 /api/v1: " + task);
            assertEquals(root + "/api/v1/services/aigc/multimodal-generation/generation", image);
            assertEquals(root + "/api/v1/services/aigc/video-generation/video-synthesis", video);
            assertEquals(root + "/api/v1/tasks/task-1", task);
        }
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    @Test
    void buildsTextToImageBodyWithoutParametersWhenAbsent() {
        JsonNode body = client.buildImageBody(new BailianMediaClient.ImageRequest(
                "一只猫", null, null, null, null, null, null, null, null));
        assertEquals("qwen-image-3.0-pro", body.path("model").asText());
        JsonNode content = body.path("input").path("messages").path(0).path("content");
        assertEquals(1, content.size());
        assertEquals("一只猫", content.path(0).path("text").asText());
        assertFalse(body.has("parameters"), "未传可选参数时不应带 parameters");
    }

    @Test
    void buildsImageEditBodyWithBase64ReferenceAndParameters() {
        JsonNode body = client.buildImageBody(new BailianMediaClient.ImageRequest(
                "改成蓝色", "data:image/png;base64,AAA", "1024*1024", "模糊", false, true, 42L, 3, true));
        JsonNode content = body.path("input").path("messages").path(0).path("content");
        assertEquals(2, content.size());
        assertEquals("data:image/png;base64,AAA", content.path(0).path("image").asText());
        assertEquals("改成蓝色", content.path(1).path("text").asText());
        JsonNode params = body.path("parameters");
        assertEquals("1024*1024", params.path("size").asText());
        assertEquals("模糊", params.path("negative_prompt").asText());
        assertFalse(params.path("prompt_extend").asBoolean(true));
        assertTrue(params.path("watermark").asBoolean(false));
        assertEquals(42L, params.path("seed").asLong());
        assertEquals(3, params.path("n").asInt());
        assertTrue(params.path("enable_thinking").asBoolean(false));
    }

    @Test
    void buildsVideoBodyWithMediaAndParameters() {
        JsonNode body = client.buildVideoBody(new BailianMediaClient.VideoRequest(
                "轻微发光", List.of(new BailianMediaClient.MediaRef("first_frame", "data:image/png;base64,BBB")),
                "480P", "adaptive", 2, false, "auto"));
        assertEquals("happywan", body.path("model").asText());
        assertEquals("轻微发光", body.path("input").path("prompt").asText());
        JsonNode media = body.path("input").path("media");
        assertEquals(1, media.size());
        assertEquals("first_frame", media.path(0).path("type").asText());
        assertEquals("data:image/png;base64,BBB", media.path(0).path("url").asText());
        JsonNode params = body.path("parameters");
        assertEquals("480P", params.path("resolution").asText());
        assertEquals("adaptive", params.path("ratio").asText());
        assertEquals(2, params.path("duration").asInt());
        assertFalse(params.path("audio").asBoolean(true));
        assertEquals("auto", params.path("reference_task_type").asText());
    }

    @Test
    void parsesImageResponseWithUsage() {
        String json = "{\"request_id\":\"req-1\",\"output\":{\"choices\":[{\"message\":{\"content\":"
                + "[{\"type\":\"image\",\"image\":\"https://example.com/a.png\"}]}}]},"
                + "\"usage\":{\"output_width\":1024,\"output_height\":1024}}";
        BailianMediaClient.ImageResult result = client.parseImageResponse(json);
        assertEquals("req-1", result.requestId());
        assertEquals("https://example.com/a.png", result.imageUrl());
        assertEquals(1024, ((Number) result.usage().get("output_width")).intValue());
        assertNull(result.usage().get("missing"));
    }

    @Test
    void parsesMultipleImagesIntoImageUrlsKeepingFirstAsImageUrl() {
        String json = "{\"request_id\":\"req-3\",\"output\":{\"choices\":[{\"message\":{\"content\":"
                + "[{\"type\":\"image\",\"image\":\"https://example.com/a.png\"},"
                + "{\"type\":\"image\",\"image\":\"https://example.com/b.png\"}]}}]}}";
        BailianMediaClient.ImageResult result = client.parseImageResponse(json);
        assertEquals(2, result.imageUrls().size());
        assertEquals("https://example.com/a.png", result.imageUrl());
        assertEquals("https://example.com/b.png", result.imageUrls().get(1));
    }

    @Test
    void parsesVideoTaskSuccessAndFailure() {
        String success = "{\"request_id\":\"r1\",\"output\":{\"task_id\":\"t1\",\"task_status\":\"SUCCEEDED\","
                + "\"video_url\":\"https://example.com/v.mp4\"},\"usage\":{\"duration\":2.0,\"SR\":480}}";
        BailianMediaClient.VideoTaskResult ok = client.parseVideoTaskResponse(success, "fallback");
        assertEquals("t1", ok.taskId());
        assertEquals("SUCCEEDED", ok.status());
        assertEquals("https://example.com/v.mp4", ok.videoUrl());
        assertEquals(2.0, ((Number) ok.usage().get("duration")).doubleValue());

        String failed = "{\"request_id\":\"r2\",\"output\":{\"task_id\":\"t2\",\"task_status\":\"FAILED\","
                + "\"code\":\"InvalidParameter\",\"message\":\"duration must be -1 or an integer from 2 to 45\"}}";
        BailianMediaClient.VideoTaskResult bad = client.parseVideoTaskResponse(failed, "fallback");
        assertEquals("FAILED", bad.status());
        assertEquals("InvalidParameter", bad.code());
        assertTrue(bad.message().contains("duration must be"));
        assertTrue(bad.videoUrl() == null || bad.videoUrl().isEmpty());
    }

    @Test
    void parsesSubmitResponse() {
        String json = "{\"request_id\":\"req-2\",\"output\":{\"task_id\":\"task-9\",\"task_status\":\"PENDING\"}}";
        // 用与 submitVideo 相同的解析口径（不实际发请求）
        try {
            JsonNode root = mapper.readTree(json);
            assertEquals("task-9", root.path("output").path("task_id").asText());
            assertEquals("PENDING", root.path("output").path("task_status").asText());
        } catch (Exception e) {
            fail(e);
        }
    }

    @Test
    void parsesErrorMessageFromBailianJsonBody() {
        assertEquals("InvalidParameter: Model not exist.",
                client.parseErrorMessage("{\"code\":\"InvalidParameter\",\"message\":\"Model not exist.\",\"request_id\":\"r\"}"));
        assertEquals("Authorization format is invalid",
                client.parseErrorMessage("{\"error\":{\"message\":\"Authorization format is invalid\"}}"));
        assertEquals("plain text", client.parseErrorMessage("plain text"));
        assertEquals("", client.parseErrorMessage(""));
        Map<String, Object> usage = client.parseVideoTaskResponse(
                "{\"output\":{\"task_id\":\"t\",\"task_status\":\"PENDING\"}}", "t").usage();
        assertNotNull(usage);
        assertTrue(usage.isEmpty());
    }
}
