package com.example.agentdeepseek.workspace.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.workspace.model.dto.MediaTicketRequest;
import com.example.agentdeepseek.workspace.model.vo.MediaTicketVO;
import com.example.agentdeepseek.workspace.support.MediaStreamTicketStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

/**
 * 生成媒体（视频）的流式播放端点。
 *
 * <h3>为什么单独做流式端点</h3>
 * <ol>
 *   <li><b>video 标签不能带鉴权头</b>：前端原先用 fetch 带 token 把整段视频拉成 blob 再播 ——
 *       大文件占内存、不能拖动进度条；这里改为「已鉴权接口申请票据 → 视频标签带票据直接流式播放」；</li>
 *   <li><b>支持 Range 分段</b>：浏览器拖动/循环播放会带 {@code Range: bytes=...} 请求头，
 *       这里按范围返回 206 + Content-Range，只读需要的字节（RandomAccessFile 定位），
 *       不再整段载入内存。</li>
 * </ol>
 *
 * <p>票据接口走正常鉴权；流端点需要被登录过滤器放行（票据本身即凭证）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/media")
@Tag(name = "媒体播放", description = "生成视频的票据签发与分段流式播放")
public class MediaStreamController {

    private final MediaStreamTicketStore ticketStore;

    public MediaStreamController(MediaStreamTicketStore ticketStore) {
        this.ticketStore = ticketStore;
    }

    /**
     * 申请媒体播放票据（需登录）。
     *
     * <p>只对「存在且是 mp4 / webm 的视频文件」签发，且必须是绝对路径 ——
     * 避免把任意文件暴露成可播放资源。</p>
     */
    @PostMapping("/ticket")
    @Operation(summary = "申请媒体播放票据", description = "返回短期有效的视频流地址，供 video 标签直接播放（支持 Range 分段）")
    public ApiResponse<MediaTicketVO> createTicket(@RequestBody MediaTicketRequest request) {
        String rawPath = request == null ? null : request.path();
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        Path path = Path.of(rawPath.trim());
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException("仅支持绝对路径");
        }
        path = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("视频文件不存在或已被删除");
        }
        String lower = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".mp4") && !lower.endsWith(".webm")) {
            throw new IllegalArgumentException("仅支持视频文件（mp4 / webm）");
        }
        MediaStreamTicketStore.IssuedTicket issued = ticketStore.issue(path);
        return ApiResponse.success(new MediaTicketVO(
                "/api/media/stream/" + issued.ticket(), issued.expiresAt()));
    }

    /**
     * 流式读取视频（凭票据；支持 Range 分段）。
     */
    @GetMapping("/stream/{ticket}")
    @Operation(summary = "流式读取视频", description = "凭票据读取视频字节，支持 Range 分段（206 Partial Content）")
    public ResponseEntity<StreamingResponseBody> stream(
            @Parameter(description = "播放票据", required = true) @PathVariable String ticket,
            @Parameter(description = "Range 请求头（bytes=start-end）", hidden = true)
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader) {
        Path file = ticketStore.resolve(ticket);
        if (file == null || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            log.warn("读取视频文件大小失败: {}", e.getMessage());
            return ResponseEntity.notFound().build();
        }
        MediaType mediaType = file.toString().toLowerCase(Locale.ROOT).endsWith(".webm")
                ? MediaType.parseMediaType("video/webm")
                : MediaType.parseMediaType("video/mp4");
        CacheControl cache = CacheControl.maxAge(Duration.ofHours(1)).cachePrivate();
        try {
            ByteRange range = parseRangeHeader(rangeHeader, size);
            if (range == null) {
                return ResponseEntity.ok()
                        .contentType(mediaType)
                        .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                        .contentLength(size)
                        .cacheControl(cache)
                        .body(out -> writeRange(file, 0L, size, out));
            }
            long length = range.end() - range.start() + 1;
            return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                    .contentType(mediaType)
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_RANGE,
                            "bytes " + range.start() + "-" + range.end() + "/" + size)
                    .contentLength(length)
                    .cacheControl(cache)
                    .body(out -> writeRange(file, range.start(), length, out));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + size)
                    .build();
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<Void> handleBadRequest(IllegalArgumentException e) {
        return ApiResponse.error(400, e.getMessage());
    }

    // ==================== Range 解析与写出 ====================

    /** 单个字节区间（闭区间） */
    record ByteRange(long start, long end) {
    }

    /**
     * 解析 {@code Range: bytes=...} 请求头（只处理单段；多段取第一段）。
     *
     * @return null 表示没有 Range 头（返回完整文件）；非法/越界抛 IllegalArgumentException（→ 416）
     */
    static ByteRange parseRangeHeader(String header, long size) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String value = header.trim();
        if (!value.startsWith("bytes=")) {
            throw new IllegalArgumentException("不支持的 Range 单位");
        }
        if (size <= 0) {
            throw new IllegalArgumentException("空文件不支持分段");
        }
        String spec = value.substring("bytes=".length()).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) {
            spec = spec.substring(0, comma).trim();
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            throw new IllegalArgumentException("Range 格式非法");
        }
        String startStr = spec.substring(0, dash).trim();
        String endStr = spec.substring(dash + 1).trim();
        try {
            if (startStr.isEmpty()) {
                // bytes=-N：最后 N 字节
                long suffix = Long.parseLong(endStr);
                if (suffix <= 0) {
                    throw new IllegalArgumentException("Range 后缀长度非法");
                }
                long start = Math.max(0L, size - suffix);
                return new ByteRange(start, size - 1);
            }
            long start = Long.parseLong(startStr);
            if (start < 0 || start >= size) {
                throw new IllegalArgumentException("Range 起点越界");
            }
            long end = endStr.isEmpty() ? size - 1 : Long.parseLong(endStr);
            if (end < start) {
                throw new IllegalArgumentException("Range 结束位置小于起点");
            }
            if (end >= size) {
                end = size - 1;
            }
            return new ByteRange(start, end);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Range 数字格式非法");
        }
    }

    /** 定位并写出指定区间（64KB 缓冲，不整段读入内存） */
    private static void writeRange(Path file, long start, long length, OutputStream out) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            raf.seek(start);
            byte[] buffer = new byte[64 * 1024];
            long remaining = length;
            while (remaining > 0) {
                int toRead = (int) Math.min(buffer.length, remaining);
                int read = raf.read(buffer, 0, toRead);
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
        }
    }
}
