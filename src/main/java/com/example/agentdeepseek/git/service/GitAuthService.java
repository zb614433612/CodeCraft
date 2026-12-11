package com.example.agentdeepseek.git.service;

import java.util.Map;

/**
 * Git 凭据管理服务（批次 5b-2）。
 *
 * <p>Token 以项目根为键加密存储在 {@code GitAuthStore}，用于 push/pull/fetch 时注入认证。
 * 单独成服务的原因：它是「安全边界」而非普通业务 —— 保存失败必须显式回错误，
 * 读取只暴露「有没有」而不回显明文。</p>
 */
public interface GitAuthService {

    /** 保存 Token（加密落盘）；失败时返回 error 而不是抛异常 */
    Map<String, Object> saveToken(String projectRoot, String token);

    /** 是否已保存 Token（只返回布尔，不回显明文） */
    Map<String, Object> hasToken(String projectRoot);

    /** 清除 Token */
    Map<String, Object> clearToken(String projectRoot);
}