package com.example.agentdeepseek.workspace.model.vo;

/**
 * 媒体播放票据响应：前端直接把 url 交给 video 标签即可（支持 Range 拖动）。
 *
 * @param url       带票据的流式播放地址（/api/media/stream/{ticket}）
 * @param expiresAt 票据过期时间（epoch millis）
 */
public record MediaTicketVO(String url, long expiresAt) {
}
