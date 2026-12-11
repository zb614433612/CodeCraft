package com.example.agentdeepseek.datasource.service;

import com.example.agentdeepseek.datasource.model.entity.DbConnection;
import com.example.agentdeepseek.datasource.model.vo.DbSchemaVO;
import com.example.agentdeepseek.datasource.model.vo.DbTableColumnsVO;
import com.example.agentdeepseek.datasource.model.vo.SqlExecuteResult;

import java.util.List;

/**
 * 外部数据库连接服务（datasource 域对外门面，批次 3 抽取）。
 *
 * <p>安全约定：密码密文存储（AES-GCM），所有出参脱敏 ——
 * {@code passwordEncrypted} / {@code passwordPlain} 一律置空，只保留 {@code hasPassword} 布尔标记。</p>
 *
 * <p>调用方：管理页控制器（增删改查、测试连接、查结构与列）、AI 工具 {@code execute_sql}
 * （按名称/id 解析连接、执行 SQL）。两者都只依赖本接口，不接触域内支持类与数据访问层。</p>
 */
public interface DbConnectionService {

    /** 可见连接列表（系统级 + 本人），出参脱敏 */
    List<DbConnection> list(Long userId);

    /** 创建连接：密码加密入库 */
    DbConnection create(DbConnection c);

    /** 更新连接：passwordPlain 非空才重加密；为空保留原密文 */
    DbConnection update(DbConnection c);

    /** 删除连接 */
    void delete(Long id);

    /** 测试连接：入参可为未保存的配置（带 passwordPlain）或仅 id（服务端解密已存密码） */
    String test(DbConnection c);

    /** 工具侧解析：按 id 或名称取连接（含解密后的明文密码，仅供建连使用，不得外泄） */
    DbConnection resolveForTool(String ref);

    /** 管理页执行 SQL（宽松模式：允许多语句与任意语句） */
    SqlExecuteResult executeSql(Long userId, Long id, String sql, Integer maxRows);

    /** 列出库内表结构 */
    List<DbSchemaVO> listSchema(Long userId, Long id);

    /** 列出某张表的列 */
    DbTableColumnsVO listColumns(Long userId, Long id, String catalog, String schema, String table);
}