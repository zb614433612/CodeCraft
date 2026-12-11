package com.example.agentdeepseek.datasource.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 外部数据库结构树（库 → 表）
 * <p>
 * 管理页「查看结构」用：先一次性拿到库与表清单，字段明细按表懒加载
 * （{@link DbTableColumnsVO}）——大库动辄上百张表，一次拉全量字段既慢又浪费。
 * </p>
 *
 * <p><b>为什么要 catalog + schema 两个维度</b>：三种目标库的层级语义并不统一。
 * MySQL 只有 catalog（库名），schema 恒为 null；PostgreSQL 是 catalog（database）
 * + schema（public 等）；H2 是 catalog（库名）+ schema（PUBLIC / INFORMATION_SCHEMA）。
 * 前端只按 {@code key} 回传，无需理解差异。</p>
 */
@Data
@Schema(description = "数据库结构（库 → 表）")
public class DbSchemaVO {

    @Schema(description = "库标识（catalog|schema，查字段时原样回传）", example = "orders|")
    private String key;

    @Schema(description = "库展示名（MySQL 为库名；带 schema 时形如 db.public）", example = "orders")
    private String label;

    @Schema(description = "catalog（MySQL 为库名；H2 / PostgreSQL 为数据库名，可能为空）")
    private String catalog;

    @Schema(description = "schema（H2=PUBLIC / PostgreSQL=public；MySQL 为空）")
    private String schema;

    @Schema(description = "表清单（按表名不区分大小写升序）")
    private List<TableBrief> tables;

    /**
     * 表概要（不含字段，字段点开再查）
     */
    @Data
    @Schema(description = "表概要")
    public static class TableBrief {

        @Schema(description = "表名", example = "db_connection")
        private String name;

        @Schema(description = "类型：TABLE / VIEW", example = "TABLE")
        private String type;

        @Schema(description = "表注释（部分数据库/驱动不支持时为空）")
        private String comment;
    }
}
