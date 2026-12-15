package com.example.agentdeepseek.llm.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.llm.model.dto.ModelListProbeRequest;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ModelListService;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Provider 模型列表拉取。
 *
 * <h3>为什么单独一个控制器</h3>
 * <p>与 {@link ProviderBalanceController} 同一组织方式：Provider 的「辅助能力」
 * （余额、模型清单）各自一个薄控制器，{@code LLMProviderController} 继续只管 CRUD，
 * 不在那个已经 240 行的文件里继续堆分支。</p>
 *
 * <h3>权限口径</h3>
 * <p>两个接口都要求管理员：它们都会让后端<b>拿库里的真实 API Key 去请求外部平台</b>，
 * 普通用户能触发等于多了一个「探测别人密钥是否有效」的通道。
 * 这与 Provider CRUD 的权限一致（{@code LLMProviderController.checkAdmin}）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/llm-providers")
@Tag(name = "LLM Provider 模型列表", description = "在线拉取各平台可用模型清单")
public class ProviderModelListController {

    private final ProviderConfigService providerConfigService;
    private final ModelListService modelListService;

    public ProviderModelListController(ProviderConfigService providerConfigService,
                                       ModelListService modelListService) {
        this.providerConfigService = providerConfigService;
        this.modelListService = modelListService;
    }

    /**
     * 拉取已保存 Provider 的模型列表（列表页「刷新模型列表」用）。
     */
    @GetMapping("/{code}/models")
    @Operation(summary = "拉取指定 Provider 的模型列表（使用已保存配置）")
    public ApiResponse<List<String>> models(@PathVariable String code, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, "权限不足，需要管理员权限");
        }
        ProviderConfig config = providerConfigService.getByCode(code);
        if (config == null) {
            return ApiResponse.error(404, "Provider [" + code + "] 不存在");
        }
        return fetch(config.getRequestTemplate(), config.getCode(), config.getBaseUrl(), config.getApiKey());
    }

    /**
     * 按给定配置<b>试拉</b>模型列表（支持尚未保存的配置）。
     *
     * <p>为什么不做成 {@code GET /{code}/models}：编辑抽屉里最常见的场景是「刚填完 Base URL、
     * 还没点保存」，库里没有记录或还是旧地址，必须由前端把表单值带上来。</p>
     */
    @PostMapping("/models/probe")
    @Operation(summary = "按给定配置试拉模型列表（可未保存）")
    public ApiResponse<List<String>> probe(@RequestBody ModelListProbeRequest request,
                                           HttpServletRequest httpRequest) {
        if (!isAdmin(httpRequest)) {
            return ApiResponse.error(403, "权限不足，需要管理员权限");
        }
        if (request == null || request.getBaseUrl() == null || request.getBaseUrl().isBlank()) {
            return ApiResponse.error(400, "请先填写 Base URL，再拉取模型列表");
        }
        return fetch(request.getRequestTemplate(), request.getCode(),
                request.getBaseUrl(), resolveProbeApiKey(request));
    }

    /**
     * 统一出口：把服务层抛出的「用户可读原因」转成 400，其余按 500 并记日志。
     *
     * <p>为什么不依赖 {@code GlobalExceptionHandler}：它目前只处理上传超限，
     * 未捕获的 {@code IllegalArgumentException} 会被 Spring 兜成 500，
     * 前端只会看到「服务器错误」，把「API Key 无效」这种明确原因丢掉。</p>
     */
    private ApiResponse<List<String>> fetch(String template, String code, String baseUrl, String apiKey) {
        try {
            return ApiResponse.success(modelListService.fetch(template, code, baseUrl, apiKey));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.warn("模型列表拉取失败: code={}, error={}", code, e.getMessage());
            return ApiResponse.error(500, "拉取模型列表失败：" + e.getMessage());
        }
    }

    /**
     * 试拉时的 Key 解析：前端拿到的是掩码，必须回落到库里的真实值。
     *
     * <p>{@code ****} 是详情接口的脱敏结果；直接发出去只会得到 401，用户会以为是平台不支持。</p>
     */
    private String resolveProbeApiKey(ModelListProbeRequest request) {
        String apiKey = request.getApiKey();
        if (apiKey != null && !apiKey.isBlank() && !"****".equals(apiKey)) {
            return apiKey;
        }
        String code = request.getCode();
        if (code == null || code.isBlank()) {
            return null;
        }
        ProviderConfig saved = providerConfigService.getByCode(code);
        return saved == null ? null : saved.getApiKey();
    }

    private static boolean isAdmin(HttpServletRequest request) {
        return "admin".equals(request.getAttribute("userRole"));
    }
}