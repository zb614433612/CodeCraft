package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.Role;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 角色数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/RoleMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface RoleMapper {

    List<Role> selectAll();

    Role selectByCode(@Param("code") String code);

    Role selectById(@Param("id") Long id);

    int insert(Role role);

    int update(Role role);

    int delete(@Param("id") Long id);
}
