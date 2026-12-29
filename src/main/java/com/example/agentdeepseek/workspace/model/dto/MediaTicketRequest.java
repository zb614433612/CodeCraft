package com.example.agentdeepseek.workspace.model.dto;

/**
 * 申请媒体播放票据的请求。
 *
 * @param path 视频文件绝对路径（生成媒体落在工作区 .codecraft/generated-media/ 下）
 */
public record MediaTicketRequest(String path) {
}
