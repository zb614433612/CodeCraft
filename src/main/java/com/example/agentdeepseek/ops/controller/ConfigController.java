package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.service.ConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/config")
@Tag(name = "系统配置", description = "动态配置项管理")
public class ConfigController {

    private final ConfigService configService;

    public ConfigController(ConfigService configService) {
        this.configService = configService;
    }

    @Operation(summary = "获取配置项")
    @GetMapping("/{key}")
    public ApiResponse<Map<String, String>> getConfig(@PathVariable String key) {
        String value = configService.getValue(key);
        return ApiResponse.success(Map.of("key", key, "value", value != null ? value : ""));
    }

    @Operation(summary = "更新配置项")
    @PutMapping("/{key}")
    public ApiResponse<Void> setConfig(@PathVariable String key, @RequestBody Map<String, String> body) {
        String value = body.get("value");
        configService.setValue(key, value);
        log.info("配置已更新: key={}", key);
        return ApiResponse.success(null);
    }
}
