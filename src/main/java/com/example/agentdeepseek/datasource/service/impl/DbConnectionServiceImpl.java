package com.example.agentdeepseek.datasource.service.impl;

import com.example.agentdeepseek.datasource.mapper.DbConnectionMapper;
import com.example.agentdeepseek.datasource.model.entity.DbConnection;
import com.example.agentdeepseek.datasource.model.vo.DbSchemaVO;
import com.example.agentdeepseek.datasource.model.vo.DbTableColumnsVO;
import com.example.agentdeepseek.datasource.model.vo.SqlExecuteResult;
import com.example.agentdeepseek.datasource.service.DbConnectionService;
import com.example.agentdeepseek.datasource.support.CredentialCipher;
import com.example.agentdeepseek.datasource.support.DbConnectionManager;
import com.example.agentdeepseek.datasource.support.SqlExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 外部数据库连接配置服务（Phase 20）
 * <p>
 * CRUD + 测试连接 + 工具解析 + 管理页执行 SQL。安全约定：密码密文存储（CredentialCipher AES-GCM），
 * 所有出参脱敏（passwordEncrypted/passwordPlain 置空，仅 hasPassword 布尔标记）。
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DbConnectionServiceImpl implements DbConnectionService {

    private final DbConnectionMapper dbConnectionMapper;
    private final CredentialCipher credentialCipher;
    private final DbConnectionManager dbConnectionManager;
    private final SqlExecutor sqlExecutor;

    /** 可见连接列表（系统级 + 本人），出参脱敏 */
    @Override
    public List<DbConnection> list(Long userId) {
        List<DbConnection> rows = dbConnectionMapper.selectVisible(userId);
        List<DbConnection> result = new ArrayList<>(rows.size());
        for (DbConnection c : rows) {
            result.add(sanitize(c));
        }
        return result;
    }

    /** 创建连接：密码加密入库 */
    @Override
    public DbConnection create(DbConnection c) {
        validate(c, true);
        LocalDateTime now = LocalDateTime.now();
        c.setCreatedAt(now);
        c.setUpdatedAt(now);
        if (c.getEnabled() == null) {
            c.setEnabled(1);
        }
        c.setPasswordEncrypted(credentialCipher.encrypt(c.getPasswordPlain()));
        dbConnectionMapper.insert(c);
        log.info("创建数据库连接: id={}, name={}, type={}, host={}", c.getId(), c.getName(), c.getDbType(), c.getHost());
        return sanitize(c);
    }

    /** 更新连接：passwordPlain 非空才重加密；为空保留原密文 */
    @Override
    public DbConnection update(DbConnection c) {
        if (c.getId() == null) {
            throw new IllegalArgumentException("缺少连接 id");
        }
        DbConnection existing = dbConnectionMapper.selectById(c.getId())
                .orElseThrow(() -> new IllegalArgumentException("连接不存在: id=" + c.getId()));
        validate(c, false);
        c.setCreatedAt(existing.getCreatedAt());
        c.setUpdatedAt(LocalDateTime.now());
        if (c.getPasswordPlain() != null && !c.getPasswordPlain().isEmpty()) {
            c.setPasswordEncrypted(credentialCipher.encrypt(c.getPasswordPlain()));
        } else {
            c.setPasswordEncrypted(existing.getPasswordEncrypted());
        }
        dbConnectionMapper.update(c);
        log.info("更新数据库连接: id={}, name={}", c.getId(), c.getName());
        return sanitize(c);
    }

    @Override
    public void delete(Long id) {
        dbConnectionMapper.delete(id);
        log.info("删除数据库连接: id={}", id);
    }

    /** 测试连接：入参可为未保存的配置（带 passwordPlain）或仅 id（服务端解密已存密码） */
    @Override
    public String test(DbConnection c) {
        DbConnection target = c;
        if (c.getId() != null && (c.getPasswordPlain() == null || c.getPasswordPlain().isEmpty())) {
            DbConnection stored = dbConnectionMapper.selectById(c.getId())
                    .orElseThrow(() -> new IllegalArgumentException("连接不存在: id=" + c.getId()));
            target = stored;
        }
        // dbType 缺省（前端编辑只传 id 时）从已存配置补齐
        if (target.getDbType() == null && c.getDbType() != null) {
            target.setDbType(c.getDbType());
        }
        return dbConnectionManager.testConnection(target);
    }

    /**
     * 工具解析：execute_sql connection 参数（名称或 id）→ 启用连接配置（含解密明文）。
     *
     * @return 命中返回配置；未命中/已停用返回 null
     */
    @Override
    public DbConnection resolveForTool(String ref) {
        DbConnection c = dbConnectionManager.resolve(ref);
        if (c == null) {
            return null;
        }
        if (c.getEnabled() == null || c.getEnabled() != 1) {
            log.warn("数据库连接已停用，拒绝工具访问: name={}, id={}", c.getName(), c.getId());
            return null;
        }
        return c;
    }

    /**
     * 执行 SQL（管理页「执行 SQL」）：校验连接可见性与启用状态后执行，返回结构化多结果。
     * 宽松模式：允许任意语句与多条语句（分号分隔按顺序执行）；MySQL 多语句依赖
     * allowMultiQueries=true（DbConnectionManager 构建 URL 时默认开启）。
     *
     * @param userId  当前用户（连接可见性校验：系统级或本人）
     * @param id      连接 id
     * @param sql     SQL 语句（支持多条，按顺序执行）
     * @param maxRows 每个查询结果集的最大返回行数（可选，默认 200，上限 1000）
     */
    @Override
    public SqlExecuteResult executeSql(Long userId, Long id, String sql, Integer maxRows) {
        // 宽松检查（管理页：允许任意语句与多条语句）
        SqlExecutor.CheckResult check = sqlExecutor.checkUi(sql);
        if (!check.ok()) {
            throw new IllegalArgumentException(uiCheckErrorMessage(check));
        }
        DbConnection conn = requireUsable(userId, id, "执行 SQL");
        String dbLabel = buildDbLabel(conn);
        log.info("管理页执行 SQL: id={}, name={}, sqlLength={}", id, conn.getName(), sql.length());
        try (Connection physical = dbConnectionManager.open(conn)) {
            return sqlExecutor.execute(physical, sql, dbLabel, maxRows);
        } catch (SQLException e) {
            // try-with-resources 关闭连接异常（执行异常为 RuntimeException，由 Controller 统一处理）
            log.warn("执行 SQL 关闭连接异常: id={}, err={}", id, e.getMessage());
            throw new RuntimeException("执行失败: " + e.getMessage(), e);
        }
    }

    // ==================== 结构浏览（库 / 表 / 字段） ====================

    /**
     * 结构浏览第一级：库 → 表清单（不含字段）。
     *
     * <p><b>为什么字段不一起返回</b>：一次 {@code getTables} 就能拿到所有表，而字段要按表逐张
     * {@code getColumns}；业务库动辄上百张表，用户往往只看其中一两张，全量拉取纯属浪费。
     * 所以这里只给骨架，字段由 {@link #listColumns} 按需加载。</p>
     *
     * <p><b>为什么只调一次 getTables(null, null, ...)</b>：三种目标的层级语义不同——MySQL 只有
     * catalog，PostgreSQL 是 catalog + schema，H2 是 catalog + PUBLIC。统一按结果集里回填的
     * {@code TABLE_CAT}/{@code TABLE_SCHEM} 分组，前端拿到的是同一种「库 → 表」结构。</p>
     */
    @Override
    public List<DbSchemaVO> listSchema(Long userId, Long id) {
        DbConnection cfg = requireUsable(userId, id, "查看结构");
        Map<String, DbSchemaVO> groups = new LinkedHashMap<>();
        try (Connection physical = dbConnectionManager.open(cfg)) {
            DatabaseMetaData meta = physical.getMetaData();
            try (ResultSet rs = meta.getTables(null, null, "%", new String[]{"TABLE", "VIEW"})) {
                while (rs.next()) {
                    String catalog = trimToNull(rs.getString("TABLE_CAT"));
                    String schema = trimToNull(rs.getString("TABLE_SCHEM"));
                    String tableName = trimToNull(rs.getString("TABLE_NAME"));
                    if (tableName == null || isSystemScope(catalog) || isSystemScope(schema)) {
                        continue;
                    }
                    String key = (catalog == null ? "" : catalog) + "|" + (schema == null ? "" : schema);
                    DbSchemaVO group = groups.get(key);
                    if (group == null) {
                        group = new DbSchemaVO();
                        group.setKey(key);
                        group.setCatalog(catalog);
                        group.setSchema(schema);
                        group.setLabel(buildSchemaLabel(catalog, schema));
                        group.setTables(new ArrayList<>());
                        groups.put(key, group);
                    }
                    DbSchemaVO.TableBrief brief = new DbSchemaVO.TableBrief();
                    brief.setName(tableName);
                    brief.setType(rs.getString("TABLE_TYPE"));
                    brief.setComment(trimToNull(rs.getString("REMARKS")));
                    group.getTables().add(brief);
                }
            }
        } catch (SQLException e) {
            log.warn("读取数据库结构失败: id={}, err={}", id, e.getMessage());
            throw new RuntimeException("读取数据库结构失败: " + e.getMessage(), e);
        }
        List<DbSchemaVO> result = new ArrayList<>(groups.values());
        for (DbSchemaVO group : result) {
            group.getTables().sort(Comparator.comparing(DbSchemaVO.TableBrief::getName, String.CASE_INSENSITIVE_ORDER));
        }
        log.info("读取数据库结构: id={}, 库数={}, 表数={}", id, result.size(),
                result.stream().mapToInt(g -> g.getTables() == null ? 0 : g.getTables().size()).sum());
        return result;
    }

    /**
     * 结构浏览第二级：某张表的字段明细。
     *
     * @param catalog 库标识（由 listSchema 的 key 拆出；MySQL 为库名，可为空）
     * @param schema  模式（H2=PUBLIC / PostgreSQL=public；MySQL 为空）
     * @param table   表名
     */
    @Override
    public DbTableColumnsVO listColumns(Long userId, Long id, String catalog, String schema, String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("缺少表名");
        }
        DbConnection cfg = requireUsable(userId, id, "查看结构");
        String cat = trimToNull(catalog);
        String sch = trimToNull(schema);
        try (Connection physical = dbConnectionManager.open(cfg)) {
            DatabaseMetaData meta = physical.getMetaData();
            Set<String> primaryKeys = readPrimaryKeys(meta, cat, sch, table);
            List<DbTableColumnsVO.ColumnInfo> columns = new ArrayList<>();
            try (ResultSet rs = meta.getColumns(cat, sch, table, "%")) {
                while (rs.next()) {
                    DbTableColumnsVO.ColumnInfo info = new DbTableColumnsVO.ColumnInfo();
                    info.setName(rs.getString("COLUMN_NAME"));
                    info.setDataType(rs.getString("TYPE_NAME"));
                    int size = rs.getInt("COLUMN_SIZE");
                    info.setSize(rs.wasNull() ? null : size);
                    int scale = rs.getInt("DECIMAL_DIGITS");
                    info.setScale(rs.wasNull() ? null : scale);
                    info.setNullable(rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls);
                    info.setDefaultValue(trimToNull(rs.getString("COLUMN_DEF")));
                    info.setComment(trimToNull(rs.getString("REMARKS")));
                    info.setPrimaryKey(primaryKeys.contains(info.getName()));
                    info.setAutoIncrement("YES".equalsIgnoreCase(safeGet(rs, "IS_AUTOINCREMENT")));
                    columns.add(info);
                }
            }
            if (columns.isEmpty()) {
                throw new IllegalArgumentException("未找到表 " + table + " 的字段（表可能已删除，或当前账号无权限）");
            }
            DbTableColumnsVO vo = new DbTableColumnsVO();
            vo.setTable(table);
            vo.setColumns(columns);
            log.info("读取表字段: id={}, table={}, 字段数={}", id, table, columns.size());
            return vo;
        } catch (SQLException e) {
            log.warn("读取表字段失败: id={}, table={}, err={}", id, table, e.getMessage());
            throw new RuntimeException("读取表字段失败: " + e.getMessage(), e);
        }
    }

    /** 读取主键列名集合：视图 / 无主键表的驱动行为不一，取不到就当没有，不影响字段清单 */
    private Set<String> readPrimaryKeys(DatabaseMetaData meta, String catalog, String schema, String table) {
        Set<String> keys = new HashSet<>();
        try (ResultSet rs = meta.getPrimaryKeys(catalog, schema, table)) {
            while (rs.next()) {
                keys.add(rs.getString("COLUMN_NAME"));
            }
        } catch (SQLException e) {
            log.debug("读取主键失败（忽略）: table={}, err={}", table, e.getMessage());
        }
        return keys;
    }

    /** 取元数据里可能不存在的列（部分驱动无 IS_AUTOINCREMENT，取不到返回 null） */
    private String safeGet(ResultSet rs, String column) {
        try {
            return rs.getString(column);
        } catch (SQLException e) {
            return null;
        }
    }

    /** 库展示名：catalog + 非默认 schema；都为空时退回「默认库」 */
    private String buildSchemaLabel(String catalog, String schema) {
        String base = catalog == null ? "" : catalog;
        if (schema != null && !isDefaultSchema(schema)) {
            base = base.isEmpty() ? schema : base + "." + schema;
        }
        return base.isEmpty() ? "默认库" : base;
    }

    /** 默认 schema 不体现在展示名里（H2=PUBLIC / PostgreSQL=public），避免 codecraft.PUBLIC 这类噪音 */
    private boolean isDefaultSchema(String schema) {
        return "public".equalsIgnoreCase(schema) || "dbo".equalsIgnoreCase(schema);
    }

    /** 系统库 / 系统 schema 过滤：INFORMATION_SCHEMA、pg_catalog 这类内部对象不展示 */
    private boolean isSystemScope(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String lower = name.trim().toLowerCase();
        return lower.equals("information_schema")
                || lower.equals("performance_schema")
                || lower.equals("pg_catalog")
                || lower.startsWith("pg_toast")
                || lower.equals("mysql")
                || lower.equals("sys")
                || lower.equals("system_lobs");
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 结构浏览 / 执行 SQL 的统一前置校验：连接存在、当前用户可见、已启用，并解密密码到内存。
     *
     * @param actionLabel 停用提示里的动作名（如「执行 SQL」「查看结构」）
     */
    private DbConnection requireUsable(Long userId, Long id, String actionLabel) {
        DbConnection conn = dbConnectionMapper.selectById(id)
                .orElseThrow(() -> new IllegalArgumentException("连接不存在: id=" + id));
        if (conn.getUserId() != null && !conn.getUserId().equals(userId)) {
            throw new IllegalArgumentException("无权访问该数据库连接");
        }
        if (conn.getEnabled() == null || conn.getEnabled() != 1) {
            throw new IllegalArgumentException("连接已停用，请先启用后再" + actionLabel);
        }
        conn.setPasswordPlain(credentialCipher.decrypt(conn.getPasswordEncrypted()));
        return conn;
    }

    /** 构建目标库描述（结果标注用，避免与系统库混淆） */
    private String buildDbLabel(DbConnection conn) {
        String hostLabel = "h2".equals(conn.getDbType())
                ? conn.getDatabaseName()
                : conn.getHost() + ":" + (conn.getPort() != null ? conn.getPort() : "默认端口") + "/" + conn.getDatabaseName();
        return "外部库[" + conn.getName() + "] " + conn.getDbType() + "@" + hostLabel;
    }

    /** 宽松检查失败 → 用户提示消息 */
    private String uiCheckErrorMessage(SqlExecutor.CheckResult check) {
        return switch (check.error()) {
            case EMPTY -> "SQL 不能为空";
            case TOO_LONG -> "SQL 语句 " + check.sqlLength() + " 字符超出 " + SqlExecutor.MAX_SQL_LENGTH_UI + " 字符限制，请精简后重试";
            default -> "SQL 检查未通过：" + check.error();
        };
    }

    /** 出参脱敏：密文/明文密码一律置空，仅暴露 hasPassword */
    private DbConnection sanitize(DbConnection c) {
        boolean hasPwd = c.getPasswordEncrypted() != null && !c.getPasswordEncrypted().isEmpty();
        c.setPasswordEncrypted(null);
        c.setPasswordPlain(null);
        c.setHasPassword(hasPwd);
        return c;
    }

    private void validate(DbConnection c, boolean creating) {
        if (creating && (c.getName() == null || c.getName().isBlank())) {
            throw new IllegalArgumentException("连接名称不能为空（execute_sql 用名称或 id 指定）");
        }
        if (creating && (c.getDbType() == null || c.getDbType().isBlank())) {
            throw new IllegalArgumentException("数据库类型不能为空（mysql / postgresql / h2）");
        }
        String type = c.getDbType() == null ? "" : c.getDbType().toLowerCase();
        if (!List.of("mysql", "postgresql", "h2").contains(type)) {
            throw new IllegalArgumentException("不支持的数据库类型: " + c.getDbType() + "（仅支持 mysql / postgresql / h2）");
        }
        c.setDbType(type);
        if (!"h2".equals(type) && (c.getHost() == null || c.getHost().isBlank())) {
            throw new IllegalArgumentException("主机地址不能为空");
        }
        if (c.getDatabaseName() == null || c.getDatabaseName().isBlank()) {
            throw new IllegalArgumentException("数据库名不能为空");
        }
        // 密码：创建时必须提供（除 h2 无密码场景）；更新时可选（空=不改）
        if (creating && (c.getPasswordPlain() == null || c.getPasswordPlain().isEmpty())
                && !(c.getUsername() == null || c.getUsername().isBlank() || "sa".equals(c.getUsername()))) {
            throw new IllegalArgumentException("密码不能为空");
        }
    }
}
