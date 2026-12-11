package com.example.agentdeepseek.datasource.mapper;

import com.example.agentdeepseek.datasource.model.entity.DbConnection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 外部数据库连接配置数据访问接口。
 *
 * <p><b>批次 3 起 SQL 全部外置</b>：{@code src/main/resources/mapper/datasource/DbConnectionMapper.xml}。
 * 本接口只保留方法声明与非 SQL 注解。</p>
 */
@Mapper
@Repository
public interface DbConnectionMapper {

    /** 按 id 查（不存在返回 empty） */
    Optional<DbConnection> selectById(Long id);

    /** 可见连接列表：系统级（user_id 为空）+ 本人（按创建时间倒序） */
    List<DbConnection> selectVisible(@Param("userId") Long userId);

    /** 全部连接（admin 用） */
    List<DbConnection> selectAll();

    /** 新增（自增主键回填 id，见 XML 的 useGeneratedKeys） */
    int insert(DbConnection connection);

    /** 更新 */
    int update(DbConnection connection);

    /** 删除 */
    int delete(Long id);
}