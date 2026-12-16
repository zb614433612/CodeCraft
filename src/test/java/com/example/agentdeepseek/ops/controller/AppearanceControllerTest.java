package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.ops.support.BackgroundStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.ResourceRegionHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 背景媒体读取接口测试（支持视频后新增）。
 *
 * <p><b>回归目标</b>：</p>
 * <ol>
 *   <li>mp4 / webm 必须返回对应的 video Content-Type —— 否则 video 元素拿不到可播类型，背景直接黑屏；</li>
 *   <li>图片（含 gif 动图）的类型映射不能被视频分支改坏；</li>
 *   <li>带 Range 请求头必须返回 206 与 Content-Range —— 视频循环与拖动靠它，否则每次都要整段下载；</li>
 *   <li>文件不存在返回 404（不抛 500）。</li>
 * </ol>
 */
class AppearanceControllerTest {

    @TempDir
    Path tempDir;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        BackgroundStore store = new BackgroundStore(tempDir.toString());
        // standalone 的默认消息转换器不带分段响应转换器；真实应用由 WebMvcConfigurationSupport 注册，
        // 这里显式补上，才能测到「Range 头 → 206」这条真实链路
        mockMvc = MockMvcBuilders.standaloneSetup(new AppearanceController(store))
                .setMessageConverters(
                        new ByteArrayHttpMessageConverter(),
                        new StringHttpMessageConverter(),
                        new ResourceHttpMessageConverter(),
                        new ResourceRegionHttpMessageConverter(),
                        // 上传/删除接口返回 ApiResponse（JSON），需要 JSON 转换器
                        new MappingJackson2HttpMessageConverter())
                .build();
    }

    @Test
    @DisplayName("读取 mp4 背景：Content-Type 为 video/mp4，并声明支持分段")
    void readMp4() throws Exception {
        Files.write(tempDir.resolve("v1.mp4"), "0123456789".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/api/appearance/file/v1.mp4"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "video/mp4"))
                .andExpect(header().string("Accept-Ranges", "bytes"));
    }

    @Test
    @DisplayName("读取 webm 背景：Content-Type 为 video/webm")
    void readWebm() throws Exception {
        Files.write(tempDir.resolve("v1.webm"), "0123456789".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/api/appearance/file/v1.webm"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "video/webm"));
    }

    @Test
    @DisplayName("读取 gif 动图背景：类型映射保持 image/gif（不被视频分支改坏）")
    void readGif() throws Exception {
        Files.write(tempDir.resolve("a.gif"), "GIF89a".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/api/appearance/file/a.gif"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/gif"));
    }

    @Test
    @DisplayName("带 Range 请求头：返回 206 与 Content-Range（视频循环播放的基础）")
    void rangeRequest() throws Exception {
        Files.write(tempDir.resolve("v2.mp4"), "0123456789".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/api/appearance/file/v2.mp4").header("Range", "bytes=0-3"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 0-3/10"));
    }

    @Test
    @DisplayName("文件不存在：返回 404")
    void missingFile() throws Exception {
        mockMvc.perform(get("/api/appearance/file/not-exist.mp4"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("换背景带 oldUrl：新文件存好之后旧文件被删除")
    void uploadDeletesOldFile() throws Exception {
        Path old = tempDir.resolve("old.png");
        Files.write(old, "old".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/appearance/background")
                        .file(new MockMultipartFile("file", "new.png", "image/png",
                                "new-bytes".getBytes(StandardCharsets.UTF_8)))
                        .param("oldUrl", BackgroundStore.URL_PREFIX + "old.png"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"url\"")));

        assertFalse(Files.exists(old), "旧背景文件应被删除");
    }

    @Test
    @DisplayName("上传失败（类型不支持）时旧文件必须还在：不能先删旧再存新")
    void failedUploadKeepsOldFile() throws Exception {
        Path old = tempDir.resolve("old.png");
        Files.write(old, "old".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/appearance/background")
                        .file(new MockMultipartFile("file", "bad.mov", "video/quicktime",
                                "mov".getBytes(StandardCharsets.UTF_8)))
                        .param("oldUrl", BackgroundStore.URL_PREFIX + "old.png"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("400")));

        assertTrue(Files.exists(old), "上传失败时旧背景文件不能丢");
    }

    @Test
    @DisplayName("DELETE 删除背景文件；非法 URL 也按成功返回且不误删")
    void deleteBackground() throws Exception {
        Path file = tempDir.resolve("to-delete.png");
        Files.write(file, "x".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(delete("/api/appearance/background")
                        .param("url", BackgroundStore.URL_PREFIX + "to-delete.png"))
                .andExpect(status().isOk());
        assertFalse(Files.exists(file), "文件应被删除");

        mockMvc.perform(delete("/api/appearance/background")
                        .param("url", "https://example.com/x.png"))
                .andExpect(status().isOk());
    }
}
