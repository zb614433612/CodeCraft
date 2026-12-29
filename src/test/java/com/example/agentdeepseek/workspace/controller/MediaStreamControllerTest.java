package com.example.agentdeepseek.workspace.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.workspace.model.dto.MediaTicketRequest;
import com.example.agentdeepseek.workspace.model.vo.MediaTicketVO;
import com.example.agentdeepseek.workspace.support.MediaStreamTicketStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 媒体流播放：Range 解析、票据签发与校验、路径限制。
 */
class MediaStreamControllerTest {

    @Test
    void parseRangeHeaderCoversStandardForms() {
        assertNull(MediaStreamController.parseRangeHeader(null, 1000));
        assertNull(MediaStreamController.parseRangeHeader("   ", 1000));

        MediaStreamController.ByteRange r1 = MediaStreamController.parseRangeHeader("bytes=0-99", 1000);
        assertNotNull(r1);
        assertEquals(0, r1.start());
        assertEquals(99, r1.end());

        MediaStreamController.ByteRange r2 = MediaStreamController.parseRangeHeader("bytes=500-", 1000);
        assertNotNull(r2);
        assertEquals(500, r2.start());
        assertEquals(999, r2.end());

        MediaStreamController.ByteRange r3 = MediaStreamController.parseRangeHeader("bytes=-200", 1000);
        assertNotNull(r3);
        assertEquals(800, r3.start());
        assertEquals(999, r3.end());

        // 结束位置超界 → 截到文件末尾
        MediaStreamController.ByteRange r4 = MediaStreamController.parseRangeHeader("bytes=900-5000", 1000);
        assertEquals(900, r4.start());
        assertEquals(999, r4.end());

        // 多段只取第一段
        MediaStreamController.ByteRange r5 = MediaStreamController.parseRangeHeader("bytes=0-9, 20-29", 1000);
        assertEquals(0, r5.start());
        assertEquals(9, r5.end());

        // 越界 / 非法 → 抛错（控制器转 416）
        assertThrows(IllegalArgumentException.class,
                () -> MediaStreamController.parseRangeHeader("bytes=1000-", 1000));
        assertThrows(IllegalArgumentException.class,
                () -> MediaStreamController.parseRangeHeader("bytes=50-10", 1000));
        assertThrows(IllegalArgumentException.class,
                () -> MediaStreamController.parseRangeHeader("items=0-10", 1000));
        assertThrows(IllegalArgumentException.class,
                () -> MediaStreamController.parseRangeHeader("bytes=abc-def", 1000));
        assertThrows(IllegalArgumentException.class,
                () -> MediaStreamController.parseRangeHeader("bytes=0-10", 0));
    }

    @Test
    void ticketStoreIssuesAndResolvesOnlyKnownTokens(@TempDir Path tempDir) throws Exception {
        MediaStreamTicketStore store = new MediaStreamTicketStore();
        Path video = tempDir.resolve("v.mp4");
        Files.write(video, new byte[]{1, 2, 3});

        MediaStreamTicketStore.IssuedTicket issued = store.issue(video);
        assertNotNull(issued.ticket());
        assertTrue(issued.expiresAt() > System.currentTimeMillis());
        assertEquals(video.toAbsolutePath().normalize(), store.resolve(issued.ticket()));
        assertNull(store.resolve("unknown-token"));
        assertNull(store.resolve(""));
    }

    @Test
    void ticketEndpointOnlyAcceptsExistingAbsoluteVideoPaths(@TempDir Path tempDir) throws Exception {
        MediaStreamTicketStore store = new MediaStreamTicketStore();
        MediaStreamController controller = new MediaStreamController(store);
        Path video = tempDir.resolve("clip.MP4");
        Files.write(video, new byte[]{1, 2, 3});
        Path image = tempDir.resolve("pic.png");
        Files.write(image, new byte[]{1, 2, 3});

        ApiResponse<MediaTicketVO> ok = controller.createTicket(new MediaTicketRequest(video.toString()));
        assertNotNull(ok.getData());
        assertTrue(ok.getData().url().startsWith("/api/media/stream/"));
        assertNotNull(store.resolve(ok.getData().url().substring("/api/media/stream/".length())));

        assertThrows(IllegalArgumentException.class,
                () -> controller.createTicket(new MediaTicketRequest("relative.mp4")));
        assertThrows(IllegalArgumentException.class,
                () -> controller.createTicket(new MediaTicketRequest(image.toString())));
        assertThrows(IllegalArgumentException.class,
                () -> controller.createTicket(new MediaTicketRequest(tempDir.resolve("missing.mp4").toString())));
        assertThrows(IllegalArgumentException.class, () -> controller.createTicket(null));
    }

    @Test
    void streamReturnsFullOrPartialContentWithRangeHeaders(@TempDir Path tempDir) throws Exception {
        MediaStreamTicketStore store = new MediaStreamTicketStore();
        MediaStreamController controller = new MediaStreamController(store);
        Path video = tempDir.resolve("clip.mp4");
        byte[] bytes = new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
        Files.write(video, bytes);
        String ticket = store.issue(video).ticket();

        ResponseEntity<StreamingResponseBody> partial = controller.stream(ticket, "bytes=2-5");
        assertEquals(HttpStatus.PARTIAL_CONTENT, partial.getStatusCode());
        assertEquals("bytes 2-5/10", partial.getHeaders().getFirst("Content-Range"));
        assertEquals("bytes", partial.getHeaders().getFirst("Accept-Ranges"));
        assertEquals(4L, partial.getHeaders().getContentLength());
        ByteArrayOutputStream partialOut = new ByteArrayOutputStream();
        partial.getBody().writeTo(partialOut);
        assertArrayEquals(new byte[]{2, 3, 4, 5}, partialOut.toByteArray());

        ResponseEntity<StreamingResponseBody> full = controller.stream(ticket, null);
        assertEquals(HttpStatus.OK, full.getStatusCode());
        assertEquals("bytes", full.getHeaders().getFirst("Accept-Ranges"));
        assertEquals(10L, full.getHeaders().getContentLength());
        ByteArrayOutputStream fullOut = new ByteArrayOutputStream();
        full.getBody().writeTo(fullOut);
        assertArrayEquals(bytes, fullOut.toByteArray());

        ResponseEntity<StreamingResponseBody> badRange = controller.stream(ticket, "bytes=20-");
        assertEquals(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, badRange.getStatusCode());
        assertEquals("bytes */10", badRange.getHeaders().getFirst("Content-Range"));

        ResponseEntity<StreamingResponseBody> missing = controller.stream("not-a-ticket", null);
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
    }
}
