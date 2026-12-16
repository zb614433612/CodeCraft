package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.support.BackgroundStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 应用外观控制器（背景图 / 背景视频）
 * <p>
 * 本地背景媒体上传、读取与删除（不上传云端 Files API）：
 * <ul>
 *   <li>{@code POST /api/appearance/background} —— 上传背景媒体（multipart，需登录），返回 {@code {"url": "/api/appearance/file/<uuid>.<ext>"}}；
 *       可选 {@code oldUrl} 在换下旧背景时一并删除旧文件，避免磁盘越攒越大</li>
 *   <li>{@code GET /api/appearance/file/{name}} —— 读取背景媒体（已由 TokenAuthenticationFilter 放行，供样式铺图 / video 引用）</li>
 *   <li>{@code DELETE /api/appearance/background?url=...} —— 删除背景媒体（需登录，移除背景时调用）</li>
 * </ul>
 * 前端将返回的 URL 存入 settingsStore.bgImageUrl；后端只负责文件，设置项不入库。
 * 图片（含动图 gif/webp）与视频（mp4/webm）走同一接口，前端按 URL 后缀分流渲染。
 * </p>
 */
@Slf4j
@RestController
@RequestMapping("/api/appearance")
@Tag(name = "外观设置", description = "背景媒体上传/删除（POST/DELETE，需登录）与读取（GET，免鉴权）")
public class AppearanceController {

    private final BackgroundStore backgroundStore;

    public AppearanceController(BackgroundStore backgroundStore) {
        this.backgroundStore = backgroundStore;
    }

    /**
     * 上传背景图（multipart），返回可访问的相对 URL。
     *
     * <p>带 {@code oldUrl} 时，<b>新文件落盘成功之后</b>再删旧文件 —— 顺序反了会出现
     * 「旧的删了、新的没存上」的丢背景。</p>
     */
    @Operation(summary = "上传背景媒体", description = "multipart 上传本地背景（图片 ≤10MB，png/jpg/jpeg/gif/webp/bmp；视频 ≤500MB，mp4/webm），返回相对 URL")
    @PostMapping("/background")
    public ApiResponse<Map<String, String>> uploadBackground(
            @Parameter(description = "背景图片或视频文件", required = true)
            @RequestParam("file") MultipartFile file,
            @Parameter(description = "换下来的旧背景 URL（可选）：新文件保存成功后删除")
            @RequestParam(value = "oldUrl", required = false) String oldUrl,
            @Parameter(description = "用户ID，由TokenAuthenticationFilter自动注入", hidden = true)
            @RequestAttribute(value = "userId", required = false) Long userId) {
        log.info("收到背景媒体上传: fileName={}, size={}, contentType={}, userId={}",
                file.getOriginalFilename(), file.getSize(), file.getContentType(), userId);
        String url = backgroundStore.save(file);
        // 新文件已落盘再删旧的（顺序反了会丢背景）
        if (oldUrl != null && !oldUrl.isBlank() && !oldUrl.equals(url)) {
            backgroundStore.deleteByUrl(oldUrl);
        }
        return ApiResponse.success(Map.of("url", url));
    }

    /**
     * 删除背景媒体文件（移除背景时调用）。
     *
     * <p>best-effort：URL 不是本前缀、文件已不存在都按成功返回 —— 移除背景的主诉求是
     * 「界面不再用它」，删文件失败不该把用户卡在这里。</p>
     */
    @Operation(summary = "删除背景媒体", description = "按 URL 删除本地背景文件（仅限本前缀，不存在也按成功返回）")
    @DeleteMapping("/background")
    public ApiResponse<Void> deleteBackground(
            @Parameter(description = "要删除的背景 URL（/api/appearance/file/<uuid>.<ext>）", required = true)
            @RequestParam("url") String url) {
        backgroundStore.deleteByUrl(url);
        return ApiResponse.success(null);
    }

    /**
     * 读取背景媒体文件（免鉴权，供前端样式铺图 / video 引用）。
     */
    @Operation(summary = "读取背景媒体", description = "按存储文件名流式返回背景图片或视频（免登录，供样式/img/video 引用）")
    @GetMapping("/file/{name:.+}")
    public ResponseEntity<Resource> file(
            @Parameter(description = "存储文件名（<uuid>.<ext>）", required = true)
            @PathVariable String name) {
        Path path = backgroundStore.resolve(name);
        if (path == null || !Files.exists(path)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(parseMediaType(name))
                // 声明支持分段读取：video 元素的循环与拖动靠它按需取段。
                // Spring 对带 Range 请求头的 Resource 响应体会自动转成 206 + Content-Range，
                // 这里只是把能力先告诉浏览器（大视频不必整段下载完才能播）。
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS).cachePublic())
                .body(new FileSystemResource(path));
    }

    private MediaType parseMediaType(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) return MediaType.IMAGE_PNG;
        if (lower.endsWith(".gif")) return MediaType.IMAGE_GIF;
        if (lower.endsWith(".webp")) return MediaType.parseMediaType("image/webp");
        if (lower.endsWith(".bmp")) return MediaType.parseMediaType("image/bmp");
        if (lower.endsWith(".mp4")) return MediaType.parseMediaType("video/mp4");
        if (lower.endsWith(".webm")) return MediaType.parseMediaType("video/webm");
        return MediaType.IMAGE_JPEG;
    }

    // ==================== 类内异常处理 ====================

    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<Void> handleBadRequest(IllegalArgumentException e) {
        log.warn("背景图参数错误: {}", e.getMessage());
        return ApiResponse.error(400, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ApiResponse<Void> handleServiceError(IllegalStateException e) {
        log.error("背景图服务错误: {}", e.getMessage());
        return ApiResponse.error(500, e.getMessage());
    }
}
