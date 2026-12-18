package com.example.agentdeepseek.ops.acp.model.vo;

import lombok.Data;

/**
 * 可选工具项（A-3 出参 / 前端 {@code AcpToolPicker} 的数据源，FA2）。
 */
@Data
public class AcpToolVO {

    /** 工具名（写入白名单的值） */
    private String name;

    /** 展示名（取工具描述首句） */
    private String title;

    /** 是否只读（{@code READONLY_SET} 模式取的就是 readOnly=true 的集合） */
    private boolean readOnly;

    /** 是否会改数据（affectsData） */
    private boolean modifiesFiles;

    /** 是否高危 */
    private boolean highRisk;
}
