package com.example.agentdeepseek.datasource.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.datasource.model.dto.SqlExecuteRequest;
import com.example.agentdeepseek.datasource.model.entity.DbConnection;
import com.example.agentdeepseek.datasource.model.vo.DbSchemaVO;
import com.example.agentdeepseek.datasource.model.vo.DbTableColumnsVO;
import com.example.agentdeepseek.datasource.model.vo.SqlExecuteResult;
import com.example.agentdeepseek.datasource.service.DbConnectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 外部数据库连接配置 API（Phase 20）
 * <p>
 * 管理 execute_sql 可访问的外部数据库连接（MySQL/PostgreSQL/H2）。
 * 安全约定：密码仅写不读——列表/详情一律不回显（hasPassword 布尔），编辑时留空=不修改。
 * 响应格式：统一 ApiResponse（{"code","message","data","timestamp"}），与前端 http-client
 * 的 request 封装（要求 code===200）契约一致。
 * </p>
 */
@Slf4j
@RestController
@RequestMapping("/api/db-connections")
@Tag(name = "外部数据库连接", description = "外部业务库连接管理（execute_sql 指定连接用）")
public class DbConnectionController {

    private final DbConnectionService dbConnectionService;

    public DbConnectionController(DbConnectionService dbConnectionService) {
        this.dbConnectionService = dbConnectionService;
    }

    /** 可见连接列表（出参脱敏） */
    @Operation(summary = "连接列表")
    @GetMapping
    public ApiResponse<List<DbConnection>> list(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        return ApiResponse.success(dbConnectionService.list(userId));
    }

    /** 创建连接（passwordPlain 明文密码由服务端加密存储） */
    @Operation(summary = "创建连接")
    @PostMapping
    public ApiResponse<DbConnection> create(@RequestBody DbConnection connection, HttpServletRequest request) {
        try {
            connection.setUserId((Long) request.getAttribute("userId"));
            return ApiResponse.success(dbConnectionService.create(connection));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /** 更新连接（passwordPlain 为空=不修改密码） */
    @Operation(summary = "更新连接")
    @PutMapping("/{id}")
    public ApiResponse<DbConnection> update(@PathVariable Long id, @RequestBody DbConnection connection,
                                            HttpServletRequest request) {
        try {
            connection.setId(id);
            return ApiResponse.success(dbConnectionService.update(connection));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /** 删除连接 */
    @Operation(summary = "删除连接")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        dbConnectionService.delete(id);
        return ApiResponse.success(null, "已删除");
    }

    /** 测试连接（已保存配置：传 id 即可，密码由服务端解密） */
    @Operation(summary = "测试已保存连接")
    @PostMapping("/{id}/test")
    public ApiResponse<Void> testSaved(@PathVariable Long id) {
        try {
            DbConnection c = new DbConnection();
            c.setId(id);
            String error = dbConnectionService.test(c);
            return error == null ? ApiResponse.success(null, "连接成功")
                    : ApiResponse.error(400, error);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /** 测试未保存连接（新增弹窗内先测试再保存：需传完整配置含 passwordPlain） */
    @Operation(summary = "测试未保存连接")
    @PostMapping("/test")
    public ApiResponse<Void> test(@RequestBody DbConnection connection) {
        try {
            String error = dbConnectionService.test(connection);
            return error == null ? ApiResponse.success(null, "连接成功")
                    : ApiResponse.error(400, error);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /**
     * 结构浏览第一级：库 → 表清单（不含字段）。
     * <p>字段按表懒加载（{@link #columns}），避免大库一次性拉全量。</p>
     */
    @Operation(summary = "连接结构（库 / 表）")
    @GetMapping("/{id}/schema")
    public ApiResponse<List<DbSchemaVO>> schema(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        try {
            return ApiResponse.success(dbConnectionService.listSchema(userId, id));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.error("读取数据库结构失败: id={}, err={}", id, e.getMessage(), e);
            return ApiResponse.error(400, "读取结构失败: " + e.getMessage());
        }
    }

    /**
     * 结构浏览第二级：某张表的字段明细。
     *
     * @param catalog 库标识（可为空；由列表接口的 key 拆出）
     * @param schema  模式（H2=PUBLIC / PostgreSQL=public，可为空）
     * @param table   表名
     */
    @Operation(summary = "表字段明细")
    @GetMapping("/{id}/schema/columns")
    public ApiResponse<DbTableColumnsVO> columns(@PathVariable Long id,
                                                 @RequestParam(required = false) String catalog,
                                                 @RequestParam(required = false) String schema,
                                                 @RequestParam String table,
                                                 HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        try {
            return ApiResponse.success(dbConnectionService.listColumns(userId, id, catalog, schema, table));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.error("读取表字段失败: id={}, table={}, err={}", id, table, e.getMessage(), e);
            return ApiResponse.error(400, "读取字段失败: " + e.getMessage());
        }
    }

    /** 执行 SQL（管理页「执行 SQL」：支持多条语句按顺序执行；查询结果按 maxRows 截断） */
    @Operation(summary = "执行 SQL")
    @PostMapping("/{id}/execute")
    public ApiResponse<SqlExecuteResult> execute(@PathVariable Long id,
                                                 @RequestBody SqlExecuteRequest requestBody,
                                                 HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        try {
            SqlExecuteResult result = dbConnectionService.executeSql(userId, id, requestBody.getSql(), requestBody.getMaxRows());
            return ApiResponse.success(result);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        } catch (Exception e) {
            log.error("执行 SQL 失败: id={}, err={}", id, e.getMessage(), e);
            return ApiResponse.error(400, "执行失败: " + e.getMessage());
        }
    }
}
