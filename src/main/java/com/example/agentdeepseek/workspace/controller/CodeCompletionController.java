package com.example.agentdeepseek.workspace.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.workspace.service.FimService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 代码补全（FIM）接口。
 *
 * <p>只有一个端点：编辑器在用户停止输入约 350ms 后，把光标前后的文本发过来，
 * 拿回一小段该插入的文本，以灰字形式显示在光标处。</p>
 *
 * <p><b>为什么是 POST 而不是 GET</b>：prefix 可能几 KB，放进 URL 会撞长度限制，
 * 也会进各种访问日志。</p>
 *
 * <p><b>为什么不用 SSE / 流式</b>：补全只有 1~2 行，等第一帧的时间和等全部差不多，
 * 流式反而要处理「已输入的内容和新到片段对不上」的状态。等整段更好处理。</p>
 */
@RestController
@RequestMapping("/api/code")
@Tag(name = "代码补全", description = "编辑器内 FIM 灰字补全")
public class CodeCompletionController {

    private final FimService fimService;

    public CodeCompletionController(FimService fimService) {
        this.fimService = fimService;
    }

    @Operation(summary = "请求一次代码补全",
            description = "返回 text 为空表示没有补全（未启用 / 无内容 / 失败，原因见 reason）")
    @PostMapping("/complete")
    public ApiResponse<FimService.Completion> complete(@RequestBody CompletionRequest request) {
        return ApiResponse.success(
                fimService.complete(request.getPrefix(), request.getSuffix(), request.getLanguage()));
    }

    /**
     * 补全请求体。
     *
     * <p>用可变类 + getter/setter 而不是 record：Jackson 对 record 的支持依赖
     * {@code jackson-databind 2.12+} 与参数名编译选项，这里用最保守的写法，
     * 避免出现「本地能跑、打包后反序列化出 null」这类只在特定构建配置下复现的问题。</p>
     */
    public static class CompletionRequest {
        /** 光标之前的文本，调用方应裁剪到 30~50 行 */
        private String prefix;
        /** 光标之后的文本，可为空 */
        private String suffix;
        /** 语言标识（如 typescript / java），当前只用于日志 */
        private String language;

        public String getPrefix() { return prefix; }
        public void setPrefix(String prefix) { this.prefix = prefix; }
        public String getSuffix() { return suffix; }
        public void setSuffix(String suffix) { this.suffix = suffix; }
        public String getLanguage() { return language; }
        public void setLanguage(String language) { this.language = language; }
    }
}
