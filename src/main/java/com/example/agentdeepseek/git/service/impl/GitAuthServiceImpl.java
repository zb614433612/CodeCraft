package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitAuthService;
import com.example.agentdeepseek.git.support.GitAuthStore;
import com.example.agentdeepseek.git.support.GitResults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Git 凭据管理服务实现（批次 5b-2：从控制器原样搬出，行为不变）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitAuthServiceImpl implements GitAuthService {

    private final GitAuthStore gitAuthStore;

    @Override
    public Map<String, Object> saveToken(String projectRoot, String token) {
        if (projectRoot == null || token == null) {
            return GitResults.error("缺少必要参数");
        }
        try {
            gitAuthStore.saveToken(projectRoot, token);
            return Map.of("success", true);
        } catch (Exception e) {
            return GitResults.error(e.getMessage());
        }
    }

    @Override
    public Map<String, Object> hasToken(String projectRoot) {
        return Map.of("hasToken", gitAuthStore.hasToken(projectRoot));
    }

    @Override
    public Map<String, Object> clearToken(String projectRoot) {
        gitAuthStore.clearToken(projectRoot);
        return Map.of("success", true);
    }
}