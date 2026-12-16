package com.example.agentdeepseek.ops.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 背景媒体存储测试（背景图 + 动图 gif/webp + 视频 mp4/webm）。
 *
 * <p><b>回归目标</b>：</p>
 * <ol>
 *   <li>图片与视频走同一套白名单与 URL 规则（后端统一前缀，前端按后缀分流渲染）；</li>
 *   <li>体积上限分类型：图片 10MB / 视频 50MB —— 视频沿用图片上限会直接传不上去；</li>
 *   <li>不支持的类型（如 .mov）必须拒绝，否则上传成功但浏览器放不出来；</li>
 *   <li>目录逃逸防护不能因为新增视频类型而失效。</li>
 * </ol>
 */
class BackgroundStoreTest {

    @TempDir
    Path tempDir;

    private BackgroundStore store;

    @BeforeEach
    void setUp() {
        store = new BackgroundStore(tempDir.toString());
    }

    @Test
    @DisplayName("图片保存：返回统一前缀的 URL，扩展名小写落盘，文件真实存在")
    void saveImage() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "bg.PNG", "image/png", "png-bytes".getBytes(StandardCharsets.UTF_8));

        String url = store.save(file);

        assertTrue(url.startsWith(BackgroundStore.URL_PREFIX), "URL 前缀不对: " + url);
        assertTrue(url.endsWith(".png"), "扩展名应小写落盘: " + url);
        String storedName = url.substring(BackgroundStore.URL_PREFIX.length());
        Path path = store.resolve(storedName);
        assertNotNull(path);
        assertTrue(Files.exists(path), "文件应已落盘");
    }

    @Test
    @DisplayName("视频保存：mp4 与 webm 放行，落盘扩展名与上传一致")
    void saveVideo() {
        String mp4Url = store.save(new MockMultipartFile(
                "file", "wall.mp4", "video/mp4", "mp4".getBytes(StandardCharsets.UTF_8)));
        String webmUrl = store.save(new MockMultipartFile(
                "file", "wall.webm", "video/webm", "webm".getBytes(StandardCharsets.UTF_8)));

        assertTrue(mp4Url.startsWith(BackgroundStore.URL_PREFIX), mp4Url);
        assertTrue(mp4Url.endsWith(".mp4"), mp4Url);
        assertTrue(webmUrl.endsWith(".webm"), webmUrl);
        assertTrue(BackgroundStore.isVideoName(mp4Url.substring(BackgroundStore.URL_PREFIX.length())));
        assertTrue(BackgroundStore.isVideoName(webmUrl.substring(BackgroundStore.URL_PREFIX.length())));
    }

    @Test
    @DisplayName("无扩展名时按 Content-Type 兜底推断（video/mp4 → .mp4）")
    void contentTypeFallback() {
        String url = store.save(new MockMultipartFile(
                "file", "blob", "video/mp4", "mp4".getBytes(StandardCharsets.UTF_8)));
        assertTrue(url.endsWith(".mp4"), "应按 Content-Type 判出 .mp4: " + url);
    }

    @Test
    @DisplayName("不支持的格式（.mov）必须拒绝，不能静默收下")
    void rejectUnsupported() {
        MultipartFile mov = new MockMultipartFile(
                "file", "clip.mov", "video/quicktime", "mov".getBytes(StandardCharsets.UTF_8));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> store.save(mov));
        assertTrue(e.getMessage().contains("mp4/webm"), e.getMessage());
    }

    @Test
    @DisplayName("体积上限分类型：图片 10MB 拦下、视频 100MB 放行、视频 500MB 超一点也拦下")
    void sizeLimitByType() {
        IllegalArgumentException imageErr = assertThrows(IllegalArgumentException.class,
                () -> store.save(sizedFile("big.png", "image/png", 10L * 1024 * 1024 + 1)));
        assertTrue(imageErr.getMessage().contains("10MB"), imageErr.getMessage());

        String okVideo = store.save(sizedFile("ok.mp4", "video/mp4", 100L * 1024 * 1024));
        assertTrue(okVideo.endsWith(".mp4"), okVideo);

        IllegalArgumentException videoErr = assertThrows(IllegalArgumentException.class,
                () -> store.save(sizedFile("big.mp4", "video/mp4", 500L * 1024 * 1024 + 1)));
        assertTrue(videoErr.getMessage().contains("500MB"), videoErr.getMessage());
    }

    @Test
    @DisplayName("目录逃逸仍被挡住（支持视频后不能漏）")
    void resolveRejectsTraversal() {
        assertNull(store.resolve("../outside.mp4"));
    }

    @Test
    @DisplayName("isVideoName 只认 mp4/webm（大小写不敏感）")
    void isVideoName() {
        assertTrue(BackgroundStore.isVideoName("abc.mp4"));
        assertTrue(BackgroundStore.isVideoName("ABC.WEBM"));
        assertFalse(BackgroundStore.isVideoName("abc.gif"));
        assertFalse(BackgroundStore.isVideoName("abc.png"));
        assertFalse(BackgroundStore.isVideoName(null));
    }

    @Test
    @DisplayName("deleteByUrl 删掉落盘文件；非本前缀 URL 静默忽略（不会误删别的文件）")
    void deleteByUrl() throws IOException {
        String url = store.save(new MockMultipartFile(
                "file", "wall.png", "image/png", "png".getBytes(StandardCharsets.UTF_8)));
        Path saved = store.resolve(url.substring(BackgroundStore.URL_PREFIX.length()));
        assertNotNull(saved);
        assertTrue(Files.exists(saved), "保存后文件应存在");

        store.deleteByUrl(url);
        assertFalse(Files.exists(saved), "删除后文件应消失");

        // 外链 / 其它前缀的 URL：不能碰到本地任何文件
        Path keep = tempDir.resolve("keep.png");
        Files.write(keep, "keep".getBytes(StandardCharsets.UTF_8));
        store.deleteByUrl("https://example.com/keep.png");
        store.deleteByUrl("/api/avatar/file/keep.png");
        assertTrue(Files.exists(keep), "非本前缀 URL 不应删除本地文件");
    }

    /** 只报体积的假文件：断言 500MB 上限没必要真分配 500MB 字节数组 */
    private static MultipartFile sizedFile(String name, String contentType, long size) {
        return new MultipartFile() {
            @Override
            public String getName() {
                return "file";
            }

            @Override
            public String getOriginalFilename() {
                return name;
            }

            @Override
            public String getContentType() {
                return contentType;
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public long getSize() {
                return size;
            }

            @Override
            public byte[] getBytes() {
                return new byte[0];
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(new byte[0]);
            }

            @Override
            public void transferTo(java.io.File dest) {
                throw new UnsupportedOperationException("测试假文件不支持落盘");
            }
        };
    }
}
