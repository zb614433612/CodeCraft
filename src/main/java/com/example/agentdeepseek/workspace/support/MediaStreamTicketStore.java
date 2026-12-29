package com.example.agentdeepseek.workspace.support;

import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 媒体流播放票据存储（进程内短期有效）。
 *
 * <h3>为什么需要票据</h3>
 * <p>{@code <video src>} 无法携带 Authorization 请求头，而项目所有接口都要求 Bearer Token。
 * 与其让视频预览退回「整段下载成 blob 再播」（无法拖动进度条、大文件占内存），
 * 不如由已鉴权的接口申请一张短期票据，视频流端点凭票据放行并支持 Range 分段。</p>
 *
 * <p><b>边界</b>：票据是 128 位随机串、2 小时过期、仅由已鉴权接口针对「存在且是
 * mp4/webm 的视频文件」签发；服务重启即全部失效，不落库。</p>
 */
@Component
public class MediaStreamTicketStore {

    /** 票据有效期：覆盖一次正常观看（含拖动/重连）即可 */
    private static final Duration TTL = Duration.ofHours(2);

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

    /** 签发一张票据，绑定规范化后的绝对路径 */
    public IssuedTicket issue(Path file) {
        cleanupExpired();
        String token = UUID.randomUUID().toString().replace("-", "");
        long expiresAt = System.currentTimeMillis() + TTL.toMillis();
        tickets.put(token, new Ticket(file.toAbsolutePath().normalize(), expiresAt));
        return new IssuedTicket(token, expiresAt);
    }

    /** 按票据取文件路径；不存在或已过期返回 null */
    public Path resolve(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        Ticket ticket = tickets.get(token);
        if (ticket == null) {
            return null;
        }
        if (ticket.expiresAt() <= System.currentTimeMillis()) {
            tickets.remove(token);
            return null;
        }
        return ticket.file();
    }

    /** 清理过期票据（每次签发时顺带执行，避免 Map 无限增长） */
    private void cleanupExpired() {
        long now = System.currentTimeMillis();
        tickets.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
    }

    public record IssuedTicket(String ticket, long expiresAt) {
    }

    private record Ticket(Path file, long expiresAt) {
    }
}
