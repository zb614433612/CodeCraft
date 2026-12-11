package com.example.agentdeepseek.datasource.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 外部数据库表字段明细
 * <p>
 * 结构浏览的第二级：用户点开某张表时才查，走 {@code DatabaseMetaData#getColumns}。
 * 主键集合额外用 {@code getPrimaryKeys} 补全（{@code getColumns} 的
 * {@code COLUMN_KEY} 只有部分驱动提供，不可靠）。
 * </p>
 */
@Data
@Schema(description = "表字段明细")
public class DbTableColumnsVO {

    @Schema(description = "表名", example = "db_connection")
    private String table;

    @Schema(description = "字段清单（按表内定义顺序）")
    private List<ColumnInfo> columns;

    /**
     * 单个字段
     */
    @Data
    @Schema(description = "字段信息")
    public static class ColumnInfo {

        @Schema(description = "字段名", example = "db_type")
        private String name;

        @Schema(description = "数据类型（驱动原始类型名，如 VARCHAR / BIGINT）", example = "VARCHAR")
        private String dataType;

        @Schema(description = "长度 / 精度（无则空）", example = "20")
        private Integer size;

        @Schema(description = "小数位（仅数值类型有意义）")
        private Integer scale;

        @Schema(description = "是否可为空")
        private Boolean nullable;

        @Schema(description = "默认值表达式（无则空）")
        private String defaultValue;

        @Schema(description = "是否主键")
        private Boolean primaryKey;

        @Schema(description = "是否自增")
        private Boolean autoIncrement;

        @Schema(description = "字段注释（部分数据库/驱动不支持时为空）")
        private String comment;
    }
}
