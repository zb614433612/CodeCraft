package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitRemoteService;
import com.example.agentdeepseek.git.support.GitCommandExecutor;
import com.example.agentdeepseek.git.support.GitResults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Git 远程仓库配置服务实现（批次 5b-2：从控制器原样搬出，行为不变）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitRemoteServiceImpl implements GitRemoteService {

    private final GitCommandExecutor gitExecutor;

    @Override
    public Map<String, Object> list(String projectRoot) {
        return GitResults.of(gitExecutor.execute(projectRoot, "remote", "-v"));
    }

    @Override
    public Map<String, Object> save(String projectRoot, String name, String url) {
        if (projectRoot == null || projectRoot.isEmpty()
                || name == null || name.isEmpty()
                || url == null || url.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot、name 或 url");
        }

        // 已存在则更新 URL，否则新增（与 /init 中的逻辑一致）
        GitCommandExecutor.GitResult check = gitExecutor.execute(projectRoot, "remote", "get-url", name);
        GitCommandExecutor.GitResult r = check.success()
                ? gitExecutor.execute(projectRoot, "remote", "set-url", name, url)
                : gitExecutor.execute(projectRoot, "remote", "add", name, url);
        return GitResults.of(r);
    }

    @Override
    public Map<String, Object> remove(String projectRoot, String name) {
        return GitResults.of(gitExecutor.execute(projectRoot, "remote", "remove", name));
    }
}