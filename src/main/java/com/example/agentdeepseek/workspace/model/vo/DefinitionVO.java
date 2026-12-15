package com.example.agentdeepseek.workspace.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 代码定义位置（Ctrl + 点击跳转的目标）。
 *
 * <p>由 {@code CodeIndexService} 基于 javac 语法树索引产出的符号填充，
 * 前端拿到后开标签并滚动到 {@code line}。</p>
 */
@Data
@Schema(description = "代码定义位置（Ctrl + 点击跳转的目标）")
public class DefinitionVO {

    @Schema(description = "绝对路径（统一 / 分隔，可直接传给 /project/read）",
            example = "E:/work/demo/src/main/java/com/demo/OrderService.java")
    private String path;

    @Schema(description = "相对项目根的路径", example = "src/main/java/com/demo/OrderService.java")
    private String relativePath;

    @Schema(description = "行号（1 起）", example = "12")
    private Integer line;

    @Schema(description = "定义类型：class / interface / enum / record / annotation / method",
            example = "interface")
    private String kind;

    @Schema(description = "该行源码（截断 160 字）", example = "public interface OrderService {")
    private String signature;

    @Schema(description = "所属类型简单名", example = "OrderService")
    private String container;

    @Schema(description = "排序分：同文件 > 同目录 > 其他", example = "240")
    private Integer score;
}
